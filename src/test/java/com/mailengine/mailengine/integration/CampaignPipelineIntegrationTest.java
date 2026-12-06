package com.mailengine.mailengine.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailengine.mailengine.dto.request.CampaignRequest;
import com.mailengine.mailengine.entity.*;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.repository.*;
import com.mailengine.mailengine.service.CampaignSendingService;
import com.mailengine.mailengine.service.CampaignService;
import com.mailengine.mailengine.service.CompositeEmailSender;
import com.mailengine.mailengine.util.SnsMessageVerifier;
import com.mailengine.mailengine.worker.EmailSenderWorker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

/**
 * The campaign pipeline end to end on a real database: create, send, the email worker, completion, pause,
 * retries, SES webhooks, error codes and the engagement-scores endpoint.
 *
 * <p>The email provider is a Mockito mock, so no email ever leaves the machine.
 */
class CampaignPipelineIntegrationTest extends PostgresIntegrationSupport {

    @MockitoBean CompositeEmailSender emailSender;
    @MockitoBean SnsMessageVerifier snsMessageVerifier;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired EmailSenderWorker worker;
    @Autowired com.mailengine.mailengine.worker.EmailQueueStore queueStore;
    @Autowired CampaignService campaignService;
    @Autowired CampaignSendingService sendingService;
    @Autowired TemplateRepository templateRepository;
    @Autowired RecipientListRepository listRepository;
    @Autowired RecipientRepository recipientRepository;
    @Autowired RecipientListMemberRepository memberRepository;

    private final AtomicInteger messageIds = new AtomicInteger();

    /** Each test starts with an empty outbox, so the worker only ever sees this test's emails. */
    @BeforeEach
    void cleanQueueAndAcceptEveryEmail() {
        jdbc.update("delete from email_queue");
        jdbc.update("update campaign_jobs set status = 'completed' where status in ('processing', 'paused')");
        when(emailSender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()))
                .thenAnswer(i -> "msg-" + messageIds.incrementAndGet());
    }

    @Test
    void creationTimesAreRecorded() throws Exception {
        long templateId = template().getId();
        long listId = listWith(1).getId();

        String body = objectMapper.writeValueAsString(Map.of(
                "name", "Audit", "subjectLine", "Hi", "fromName", "Team", "fromEmail", "team@example.test",
                "templateId", templateId, "recipientListIds", List.of(listId)));
        String response = mvc.perform(post("/api/campaigns").with(authentication(ADMIN))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andReturn().getResponse().getContentAsString();
        long campaignId = objectMapper.readTree(response).get("id").asLong();

        assertThat(jdbc.queryForObject("select created_at from campaigns where id = ?", Instant.class, campaignId))
                .as("@CreatedDate is only filled when JPA auditing is enabled")
                .isNotNull();
        assertThat(jdbc.queryForObject("select created_at from recipient_lists where id = ?", Instant.class, listId))
                .isNotNull();
    }

    @Test
    void finishedCampaignIsMarkedSentWithItsTotals() {
        long id = sentCampaign(3);

        drainQueue();

        assertThat(campaignStatus(id)).isEqualTo("sent");
        assertThat(jdbc.queryForObject("select total_sent from campaigns where id = ?", Integer.class, id)).isEqualTo(3);
        assertThat(job(id)).containsEntry("status", "completed").containsEntry("sent_count", 3)
                .containsEntry("failed_count", 0);
    }

    /** One batch of up to 20 holds the emails of both campaigns. */
    @Test
    void emailsOfTwoCampaignsInOneBatchAreCountedForTheirOwnCampaign() {
        long a = sentCampaign(2);
        long b = sentCampaign(3);

        worker.processEmailBatch();

        assertThat(job(a)).containsEntry("sent_count", 2).containsEntry("status", "completed");
        assertThat(job(b)).containsEntry("sent_count", 3).containsEntry("status", "completed");
        assertThat(campaignStatus(a)).isEqualTo("sent");
        assertThat(campaignStatus(b)).isEqualTo("sent");
    }

    /** The user clicks Pause while the worker is sending the second email. */
    @Test
    void pausingMidBatchLeavesNoEmailStuckAndResumeSendsTheRest() {
        long id = sentCampaign(5);
        AtomicInteger calls = new AtomicInteger();
        when(emailSender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenAnswer(i -> {
            if (calls.incrementAndGet() == 2) sendingService.pauseCampaign(id);
            return "msg-" + messageIds.incrementAndGet();
        });

        worker.processEmailBatch();

        assertThat(countQueue(id, "sent")).isEqualTo(2);
        assertThat(countQueue(id, "sending")).as("unsent emails of a paused campaign must go back to pending").isZero();

        sendingService.resumeCampaign(id);
        drainQueue();

        assertThat(countQueue(id, "sent")).isEqualTo(5);
        assertThat(campaignStatus(id)).isEqualTo("sent");
    }

    /** The user clicks Pause while the worker is sending the campaign's last email, which still goes out. */
    @Test
    void pausingWhileTheLastEmailIsSentStillFinishesTheCampaign() {
        long id = sentCampaign(3);
        AtomicInteger calls = new AtomicInteger();
        when(emailSender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenAnswer(i -> {
            if (calls.incrementAndGet() == 3) sendingService.pauseCampaign(id);
            return "msg-" + messageIds.incrementAndGet();
        });

        worker.processEmailBatch();

        assertThat(countQueue(id, "sent")).isEqualTo(3);
        assertThat(job(id)).containsEntry("status", "completed").containsEntry("sent_count", 3);
        assertThat(campaignStatus(id)).isEqualTo("sent");
    }

    /**
     * A pause saved just after the worker finished the campaign leaves a paused job with nothing left to send.
     * Resuming it must finish it: the worker never would, as it has no email of the campaign to send.
     */
    @Test
    void resumingAPausedCampaignWithNothingLeftToSendFinishesIt() {
        long id = sentCampaign(2);
        drainQueue();
        jdbc.update("update campaign_jobs set status = 'paused', completed_at = null where campaign_id = ?", id);
        jdbc.update("update campaigns set status = 'sending' where id = ?", id);

        sendingService.resumeCampaign(id);

        assertThat(job(id)).containsEntry("status", "completed");
        assertThat(campaignStatus(id)).isEqualTo("sent");
    }

    /** A job row written without a status (by hand, say) must still load: JobStatus has no 'queued'. */
    @Test
    void jobRowWithoutAStatusDefaultsToOneTheAppCanLoad() {
        long id = draftCampaign(1);
        jdbc.update("insert into campaign_jobs (campaign_id, total_emails) values (?, 1)", id);

        assertThat(sendingService.getJobStatus(id).getStatus())
                .isEqualTo(com.mailengine.mailengine.entity.enums.JobStatus.processing);
    }

    /** The paused campaign has more emails than fit in one batch. */
    @Test
    void pausedCampaignDoesNotBlockOtherCampaigns() {
        long paused = sentCampaign(25);
        sendingService.pauseCampaign(paused);
        long other = sentCampaign(2);

        worker.processEmailBatch();

        assertThat(countQueue(other, "sent")).isEqualTo(2);
        assertThat(countQueue(paused, "sent")).isZero();
        assertThat(countQueue(paused, "sending")).isZero();
    }

    @Test
    void emailRetriedAfterAFailureIsNotCountedAsFailed() {
        long id = sentCampaign(2);
        AtomicInteger calls = new AtomicInteger();
        when(emailSender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()))
                .thenAnswer(i -> calls.incrementAndGet() == 1 ? null : "msg-" + messageIds.incrementAndGet());

        worker.processEmailBatch();
        assertThat(job(id)).as("a failure that will be retried is not a failure yet").containsEntry("failed_count", 0);

        drainQueue();

        assertThat(job(id)).containsEntry("sent_count", 2).containsEntry("failed_count", 0)
                .containsEntry("status", "completed");
    }

    @Test
    void emailThatFailsThreeTimesIsCountedOnceAndAnAllFailedCampaignIsFailed() {
        long id = sentCampaign(1);
        when(emailSender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(null);

        drainQueue();

        assertThat(countQueue(id, "failed")).isEqualTo(1);
        assertThat(job(id)).containsEntry("failed_count", 1).containsEntry("sent_count", 0)
                .containsEntry("status", "completed");
        assertThat(campaignStatus(id)).isEqualTo("failed");
    }

    /**
     * A worker claimed the emails, then the app crashed before sending: they sit in 'sending' with an expired claim.
     */
    @Test
    void emailsClaimedByAWorkerThatDiedAreRetriedOnceTheirClaimExpires() {
        long id = sentCampaign(2);
        jdbc.update("update email_queue set status = 'sending', locked_until = ? where campaign_id = ?",
                utc(Instant.now().minus(1, ChronoUnit.MINUTES)), id);

        drainQueue();

        assertThat(countQueue(id, "sent")).isEqualTo(2);
        assertThat(campaignStatus(id)).isEqualTo("sent");
    }

    @Test
    void claimedEmailsAreNotClaimedAgainWhileTheClaimIsValid() {
        long id = sentCampaign(2);

        assertThat(queueStore.claimBatch(20)).hasSize(2);

        assertThat(queueStore.claimBatch(20))
                .as("a 10-minute claim must not look expired (it did on servers not running in UTC)")
                .isEmpty();
        assertThat(countQueue(id, "sending")).isEqualTo(2);
    }

    /**
     * The first attempt fails, so the next is due in 2 minutes; the worker runs again straight away and must not try.
     */
    @Test
    void failedEmailWaitsForItsRetryDelay() {
        long id = sentCampaign(1);
        when(emailSender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(null);

        worker.processEmailBatch();
        worker.processEmailBatch();

        assertThat(jdbc.queryForObject("select attempts from email_queue where campaign_id = ?", Integer.class, id))
                .as("the 2-minute retry delay was skipped on servers not running in UTC")
                .isEqualTo(1);
    }

    @Test
    void sendingTheSameCampaignTwiceAtOnceQueuesItOnce() throws Exception {
        long id = draftCampaign(4);
        CyclicBarrier together = new CyclicBarrier(2);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Integer> click = () -> {
                together.await();
                return mvc.perform(post("/api/campaigns/{id}/send", id).with(authentication(ADMIN)))
                        .andReturn().getResponse().getStatus();
            };
            Future<Integer> first = pool.submit(click);
            Future<Integer> second = pool.submit(click);
            List<Integer> statuses = List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));

            assertThat(countQueue(id, "pending")).as("each recipient queued exactly once").isEqualTo(4);
            assertThat(statuses).containsExactlyInAnyOrder(200, 409);
        } finally {
            pool.shutdownNow();
        }
    }

    /** One-click unsubscribe from the mail client, after queueing but before the worker reaches the email. */
    @Test
    void recipientWhoUnsubscribesMidCampaignIsSkippedAndTheCampaignStillFinishes() throws Exception {
        long id = sentCampaign(3);
        String token = jdbc.queryForObject(
                "select unsub_token from email_queue where campaign_id = ? order by id limit 1", String.class, id);
        String email = jdbc.queryForObject("select to_email from email_queue where unsub_token = ?", String.class, token);

        assertThat(mvc.perform(post("/track/unsubscribe/{token}", token)
                        .contentType(MediaType.APPLICATION_FORM_URLENCODED).content("List-Unsubscribe=One-Click"))
                .andReturn().getResponse().getStatus()).isEqualTo(200);
        drainQueue();

        assertThat(countQueue(id, "skipped")).isEqualTo(1);
        assertThat(countQueue(id, "sent")).isEqualTo(2);
        assertThat(campaignStatus(id)).isEqualTo("sent");
        assertThat(job(id)).containsEntry("status", "completed").containsEntry("sent_count", 2)
                .containsEntry("skipped_count", 1);
        assertThat(sendingService.getJobStatus(id).getProgress()).isEqualTo(100);
        assertThat(jdbc.queryForObject("select reason from suppression_list where email = ?", String.class, email))
                .as("an unsubscribe from the email also suppresses the address").isEqualTo("unsubscribed");
    }

    /** A GET is what a link scanner does, so it must not unsubscribe anyone. */
    @Test
    void openingTheUnsubscribeLinkOnlyAsksForConfirmation() throws Exception {
        long id = sentCampaign(1);
        String token = jdbc.queryForObject("select unsub_token from email_queue where campaign_id = ?", String.class, id);
        long recipientId = jdbc.queryForObject("select recipient_id from email_queue where campaign_id = ?", Long.class, id);

        var page = mvc.perform(get("/track/unsubscribe/{token}", token)).andReturn().getResponse();

        assertThat(page.getStatus()).isEqualTo(200);
        assertThat(page.getContentAsString()).contains("<form method=\"post\" action=\"" + token + "\">");
        assertThat(recipientRepository.findById(recipientId).orElseThrow().getStatus()).isEqualTo(RecipientStatus.active);
    }

    @Test
    void unsubscribingTwiceKeepsOneSuppressionEntry() throws Exception {
        long id = sentCampaign(1);
        String token = jdbc.queryForObject("select unsub_token from email_queue where campaign_id = ?", String.class, id);
        String email = jdbc.queryForObject("select to_email from email_queue where campaign_id = ?", String.class, id);

        mvc.perform(post("/track/unsubscribe/{token}", token));
        assertThat(mvc.perform(post("/track/unsubscribe/{token}", token)).andReturn().getResponse().getStatus())
                .isEqualTo(200);

        assertThat(jdbc.queryForObject("select count(*) from suppression_list where email = ?", Integer.class, email))
                .isEqualTo(1);
    }

    /** The template places the unsubscribe link itself; it must reach the unsubscribe page, not a dead redirect. */
    @Test
    void unsubscribeLinkPlacedByTheTemplateGoesStraightToTheUnsubscribePage() throws Exception {
        long id = draftCampaignWithHtml(
                "<html><body><a href=\"https://example.com\">go</a> <a href=\"{{unsubscribe_url}}\">Leave</a></body></html>");
        sendingService.sendCampaign(id);
        String html = jdbc.queryForObject("select html_content from email_queue where campaign_id = ?", String.class, id);
        String token = jdbc.queryForObject("select unsub_token from email_queue where campaign_id = ?", String.class, id);

        assertThat(html).contains("<a href=\"http://localhost:8080/track/unsubscribe/" + token + "\">Leave</a>")
                .as("the template's own link is the only one: no fallback is added").containsOnlyOnce("/track/unsubscribe/")
                .doesNotContain("{{unsubscribe_url}}");
        assertThat(trackedLinks(html)).as("only the ordinary link is click-tracked").hasSize(1);
        assertThat(mvc.perform(get("/track/unsubscribe/{token}", token)).andReturn().getResponse().getStatus())
                .isEqualTo(200);
    }

    /** {@code &amp;} in an href is HTML for {@code &}: the click must land on the URL a browser would open. */
    @Test
    void clickOnALinkWithAnEscapedAmpersandRedirectsToTheRealUrl() throws Exception {
        long id = draftCampaignWithHtml(
                "<html><body><a href=\"https://example.com/a?x=1&amp;y=2\">go</a></body></html>");
        sendingService.sendCampaign(id);
        String html = jdbc.queryForObject("select html_content from email_queue where campaign_id = ?", String.class, id);

        List<String> links = trackedLinks(html);
        assertThat(links).hasSize(1);
        var response = mvc.perform(get(links.get(0).replace("http://localhost:8080", ""))).andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getHeader("Location")).isEqualTo("https://example.com/a?x=1&y=2");
        assertThat(jdbc.queryForObject("select link_url from tracking_events where campaign_id = ? and event_type = 'click'",
                String.class, id)).isEqualTo("https://example.com/a?x=1&y=2");
    }

    /** The lookups the webhook, the worker and recipient deletes make each have an index (V6). */
    @Test
    void lookupIndexesExistAndAreValid() {
        List<String> valid = jdbc.queryForList("""
                select c.relname from pg_index i join pg_class c on c.oid = i.indexrelid
                where i.indisvalid and c.relname in
                    ('idx_email_queue_message_id', 'idx_email_queue_campaign_status', 'idx_recipient_list_members_recipient')
                """, String.class);
        assertThat(valid).containsExactlyInAnyOrder(
                "idx_email_queue_message_id", "idx_email_queue_campaign_status", "idx_recipient_list_members_recipient");
    }

    @Test
    void recipientDataCannotAddMarkupToTheEmail() {
        long id = draftCampaign(1);
        jdbc.update("""
                update recipients set first_name = '<a href="https://evil.test">x</a>'
                where id = (select recipient_id from recipient_list_members m
                            join campaign_recipient_lists c on c.recipient_list_id = m.recipient_list_id
                            where c.campaign_id = ?)""", id);
        sendingService.sendCampaign(id);

        String html = jdbc.queryForObject("select html_content from email_queue where campaign_id = ?", String.class, id);
        assertThat(html).contains("Hi &lt;a href=&quot;https://evil.test&quot;&gt;x&lt;/a&gt;")
                .doesNotContain("evil.test\">");
    }

    @Test
    void scheduledCampaignIsSentWhenItsTimeComes() {
        long due = draftCampaign(2);
        long later = draftCampaign(1);
        jdbc.update("update campaigns set status = 'scheduled', scheduled_at = ? where id = ?",
                utc(Instant.now().minus(1, ChronoUnit.MINUTES)), due);
        jdbc.update("update campaigns set status = 'scheduled', scheduled_at = ? where id = ?",
                utc(Instant.now().plus(1, ChronoUnit.DAYS)), later);

        dispatcher().dispatchDueCampaigns();

        assertThat(campaignStatus(due)).isEqualTo("sending");
        assertThat(countQueue(due, "pending")).isEqualTo(2);
        assertThat(campaignStatus(later)).as("not due yet").isEqualTo("scheduled");
    }

    /** A campaign with no recipients can never be sent. */
    @Test
    void scheduledCampaignThatCannotBeSentIsMarkedFailedInsteadOfRetriedForever() {
        long id = draftCampaign(0);
        jdbc.update("update campaigns set status = 'scheduled', scheduled_at = ? where id = ?",
                utc(Instant.now().minus(1, ChronoUnit.MINUTES)), id);

        dispatcher().dispatchDueCampaigns();

        assertThat(campaignStatus(id)).isEqualTo("failed");
    }

    private com.mailengine.mailengine.worker.ScheduledCampaignDispatcher dispatcher() {
        return applicationContext.getBean(com.mailengine.mailengine.worker.ScheduledCampaignDispatcher.class);
    }

    @Autowired org.springframework.context.ApplicationContext applicationContext;

    @Nested
    class SesWebhook {

        private String messageId;
        private Recipient recipient;

        @BeforeEach
        void anEmailWasSent() {
            when(snsMessageVerifier.verifySignature(anyString())).thenReturn(true);
            long id = sentCampaign(1);
            drainQueue();
            Map<String, Object> row = jdbc.queryForMap(
                    "select message_id, recipient_id from email_queue where campaign_id = ?", id);
            messageId = (String) row.get("message_id");
            recipient = recipientRepository.findById(((Number) row.get("recipient_id")).longValue()).orElseThrow();
        }

        @Test
        void permanentBounceMarksTheRecipientBouncedAndSuppressesTheAddress() throws Exception {
            assertThat(postSes("Bounce", "bounce", Map.of("bounceType", "Permanent"))).isEqualTo(200);

            assertThat(recipientStatus()).isEqualTo(RecipientStatus.bounced);
            assertThat(suppressedReason()).isEqualTo("bounced");
            assertThat(events("bounce")).isEqualTo(1);
        }

        @Test
        void transientBounceIsRecordedButDoesNotSuppress() throws Exception {
            assertThat(postSes("Bounce", "bounce", Map.of("bounceType", "Transient"))).isEqualTo(200);

            assertThat(recipientStatus()).isEqualTo(RecipientStatus.active);
            assertThat(suppressedReason()).isNull();
            assertThat(events("bounce")).isEqualTo(1);
        }

        @Test
        void complaintMarksTheRecipientComplainedAndSuppressesTheAddress() throws Exception {
            assertThat(postSes("Complaint", "complaint", Map.of())).isEqualTo(200);

            assertThat(recipientStatus()).isEqualTo(RecipientStatus.complained);
            assertThat(suppressedReason()).isEqualTo("complaint");
        }

        @Test
        void deliveryIsOnlyRecorded() throws Exception {
            assertThat(postSes("Delivery", "delivery", Map.of())).isEqualTo(200);

            assertThat(recipientStatus()).isEqualTo(RecipientStatus.active);
            assertThat(suppressedReason()).isNull();
            assertThat(events("delivery")).isEqualTo(1);
        }

        private int postSes(String type, String key, Map<String, Object> details) throws Exception {
            Map<String, Object> event = new HashMap<>(details);
            event.put("recipients", List.of(Map.of("emailAddress", recipient.getEmail())));
            if (type.equals("Delivery")) event.put("recipients", List.of(recipient.getEmail()));
            Map<String, Object> message = Map.of(
                    "notificationType", type, "mail", Map.of("messageId", messageId), key, event);
            String body = objectMapper.writeValueAsString(Map.of(
                    "Type", "Notification", "Message", objectMapper.writeValueAsString(message)));
            return mvc.perform(post("/webhooks/ses").contentType(MediaType.TEXT_PLAIN).content(body))
                    .andReturn().getResponse().getStatus();
        }

        private RecipientStatus recipientStatus() {
            return recipientRepository.findById(recipient.getId()).orElseThrow().getStatus();
        }

        private String suppressedReason() {
            List<String> r = jdbc.queryForList("select reason from suppression_list where email = ?",
                    String.class, recipient.getEmail());
            return r.isEmpty() ? null : r.get(0);
        }

        private int events(String type) {
            return jdbc.queryForObject("select count(*) from tracking_events where recipient_id = ? and event_type = ?",
                    Integer.class, recipient.getId(), type);
        }
    }

    @Test
    void ruleViolationsAre409AndMissingThingsAre404NotServerErrors() throws Exception {
        long sending = sentCampaign(1);

        assertThat(status(delete("/api/campaigns/{id}", sending))).as("delete a sending campaign").isEqualTo(409);
        assertThat(status(post("/api/campaigns/{id}/send", sending))).as("send twice").isEqualTo(409);
        assertThat(status(post("/api/campaigns/{id}/pause", sending + 999_999))).isEqualTo(404);
        assertThat(status(get("/api/campaigns/{id}", 999_999))).isEqualTo(404);
        assertThat(status(get("/api/templates/{id}", 999_999))).isEqualTo(404);
        assertThat(status(get("/api/analytics/campaigns/{id}/overview", 999_999))).isEqualTo(404);
        assertThat(status(get("/api/analytics/campaigns/{id}/links", 999_999))).isEqualTo(404);
    }

    private int status(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request)
            throws Exception {
        return mvc.perform(request.with(authentication(ADMIN))).andReturn().getResponse().getStatus();
    }

    @Test
    void engagementScoresEndpointReturnsJson() throws Exception {
        Recipient r = recipient("scored");
        jdbc.update("insert into engagement_scores (recipient_id, score, category, campaigns_sent) values (?, 72.5, 'high', 4)",
                r.getId());

        var response = mvc.perform(get("/api/analytics/engagement-scores").with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentAsString()).contains(r.getEmail(), "72.5", "high");
    }

    /** The JVM runs in Africa/Lagos here: reading the UTC column in local time would shift the hour by one. */
    @Test
    void openedCampaignShowsInTheTimelineAtTheRightHour() throws Exception {
        long id = sentCampaign(1);
        drainQueue();
        String pixel = jdbc.queryForObject("select pixel_token from email_queue where campaign_id = ?", String.class, id);
        Instant before = Instant.now();

        assertThat(mvc.perform(get("/track/open/{token}", pixel)).andReturn().getResponse().getStatus()).isEqualTo(200);
        var response = mvc.perform(get("/api/analytics/campaigns/{id}/timeline", id).with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        var points = objectMapper.readTree(response.getContentAsString());
        assertThat(points).hasSize(1);
        assertThat(points.get(0).get("opens").asInt()).isEqualTo(1);
        assertThat(points.get(0).get("uniqueOpens").asInt()).isEqualTo(1);
        Instant hour = Instant.parse(points.get(0).get("period").asText());
        assertThat(hour).isIn(before.truncatedTo(ChronoUnit.HOURS), Instant.now().truncatedTo(ChronoUnit.HOURS));
    }

    @Test
    void engagementScoresRefreshCountsRecentOpens() throws Exception {
        long id = sentCampaign(1);
        drainQueue();
        String pixel = jdbc.queryForObject("select pixel_token from email_queue where campaign_id = ?", String.class, id);
        long recipientId = jdbc.queryForObject("select recipient_id from email_queue where campaign_id = ?", Long.class, id);
        mvc.perform(get("/track/open/{token}", pixel));

        var response = mvc.perform(post("/api/analytics/engagement-scores/refresh").with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(jdbc.queryForMap("select campaigns_sent, campaigns_opened from engagement_scores where recipient_id = ?",
                recipientId)).containsEntry("campaigns_sent", 1).containsEntry("campaigns_opened", 1);
    }

    /** The suppression list holds addresses lower-cased; the recipient's own spelling must still match. */
    @Test
    void sendQueuesEachEligibleAddressOnceAcrossLists() throws Exception {
        RecipientList first = listWith(0);
        RecipientList second = listWith(0);
        Recipient inBoth = recipient("both");
        Recipient suppressed = recipient("Suppressed");
        Recipient unsubscribed = recipient("unsub");
        unsubscribed.setStatus(RecipientStatus.unsubscribed);
        recipientRepository.save(unsubscribed);
        Recipient lower = recipient("case");
        Recipient upper = new Recipient();
        upper.setEmail(lower.getEmail().toUpperCase(Locale.ROOT));
        upper.setFirstName("First");
        upper.setStatus(RecipientStatus.active);
        upper = recipientRepository.save(upper);
        jdbc.update("insert into suppression_list (email, reason) values (?, 'bounced')",
                suppressed.getEmail().toLowerCase(Locale.ROOT));

        addMember(first, inBoth);
        addMember(second, inBoth);
        addMember(first, suppressed);
        addMember(second, unsubscribed);
        addMember(first, upper);
        addMember(second, lower);

        CampaignRequest req = new CampaignRequest();
        req.setName("C" + SEQ.incrementAndGet());
        req.setSubjectLine("Hello");
        req.setFromName("Team");
        req.setFromEmail("team@example.test");
        req.setTemplateId(template().getId());
        req.setRecipientListIds(List.of(first.getId(), second.getId()));
        long id = campaignService.createCampaign(req).getId();

        sendingService.sendCampaign(id);

        assertThat(jdbc.queryForList("select recipient_id from email_queue where campaign_id = ? order by recipient_id",
                Long.class, id))
                .as("in both lists once; suppressed and unsubscribed left out; one of the two spellings, the older")
                .containsExactly(inBoth.getId(), lower.getId());
    }

    /** MockMvc has no proxy in front, so a forged X-Forwarded-For header must simply be ignored. */
    @Test
    void openRecordsTheConnectionsIpNotAForgedForwardedHeader() throws Exception {
        long id = sentCampaign(1);
        drainQueue();
        String pixel = jdbc.queryForObject("select pixel_token from email_queue where campaign_id = ?", String.class, id);

        mvc.perform(get("/track/open/{token}", pixel).header("X-Forwarded-For", "17.1.2.3"));

        assertThat(jdbc.queryForMap("select ip_address, is_apple_proxy from tracking_events where campaign_id = ?", id))
                .containsEntry("ip_address", "127.0.0.1")
                .containsEntry("is_apple_proxy", false);
    }

    @Test
    void openFromApplesNetworkIsFlaggedAsTheMailPrivacyProxy() throws Exception {
        long id = sentCampaign(1);
        drainQueue();
        String pixel = jdbc.queryForObject("select pixel_token from email_queue where campaign_id = ?", String.class, id);

        mvc.perform(get("/track/open/{token}", pixel)
                .header("User-Agent", "Mozilla/5.0")
                .with(request -> { request.setRemoteAddr("17.58.63.1"); return request; }));

        assertThat(jdbc.queryForObject("select is_apple_proxy from tracking_events where campaign_id = ?",
                Boolean.class, id)).isTrue();
    }

    /**
     * Four recipients: one opened only through Apple's proxy; one opened through the proxy and then clicked twice; one
     * opened for real twice (the second row from before the proxy flag existed) and confirmed the unsubscribe page
     * twice; and one never opened.
     */
    @Test
    void overviewCountsEachRecipientOnceAndAdjustsForApplesProxy() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Adjusted', 'S', 'F', 'f@example.test', 'sent', 4) returning id", Long.class);
        long proxyOnly = recipient("proxy").getId();
        long proxyThenClick = recipient("click").getId();
        long realReader = recipient("real").getId();
        recipient("silent");
        String event = "insert into tracking_events (campaign_id, recipient_id, event_type, is_apple_proxy) values (?, ?, ?, ?)";
        jdbc.update(event, campaign, proxyOnly, "open", true);
        jdbc.update(event, campaign, proxyThenClick, "open", true);
        jdbc.update(event, campaign, proxyThenClick, "click", false);
        jdbc.update(event, campaign, proxyThenClick, "click", false);
        jdbc.update(event, campaign, realReader, "open", false);
        jdbc.update(event, campaign, realReader, "open", null);
        jdbc.update(event, campaign, realReader, "unsubscribe", false);
        jdbc.update(event, campaign, realReader, "unsubscribe", false);

        var response = mvc.perform(get("/api/analytics/campaigns/{id}/overview", campaign).with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        var overview = objectMapper.readTree(response.getContentAsString());
        assertThat(overview.get("totalOpened").asInt()).as("every open event").isEqualTo(4);
        assertThat(overview.get("uniqueOpens").asInt()).as("the real reader opened twice").isEqualTo(3);
        assertThat(overview.get("openRate").asDouble()).isEqualTo(75.0);
        assertThat(overview.get("totalClicked").asInt()).as("every click event").isEqualTo(2);
        assertThat(overview.get("uniqueClicks").asInt()).isEqualTo(1);
        assertThat(overview.get("clickRate").asDouble()).as("one clicker of four, not two clicks").isEqualTo(25.0);
        assertThat(overview.get("totalUnsubscribed").asInt()).as("every unsubscribe event").isEqualTo(2);
        assertThat(overview.get("uniqueUnsubscribes").asInt()).isEqualTo(1);
        assertThat(overview.get("unsubscribeRate").asDouble()).isEqualTo(25.0);
        assertThat(overview.get("appleProxyOpens").asInt()).isEqualTo(2);
        assertThat(overview.get("adjustedOpens").asInt())
                .as("the clicker and the real reader, once each; the proxy-only open doesn't count").isEqualTo(2);
        assertThat(overview.get("adjustedOpenRate").asDouble()).isEqualTo(50.0);
    }

    /** The campaign endpoints show the same totals as the analytics overview, in the list and for one campaign. */
    @Test
    void campaignEndpointsShowTheSameTotalsAsTheOverview() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Totals', 'S', 'F', 'f@example.test', 'sent', 4) returning id", Long.class);
        long reader = recipient("reader").getId();
        long bouncer = recipient("bouncer").getId();
        String event = "insert into tracking_events (campaign_id, recipient_id, event_type) values (?, ?, ?)";
        jdbc.update(event, campaign, reader, "open");
        jdbc.update(event, campaign, reader, "open");
        jdbc.update(event, campaign, reader, "click");
        jdbc.update(event, campaign, reader, "unsubscribe");
        jdbc.update(event, campaign, reader, "complaint");
        jdbc.update(event, campaign, bouncer, "bounce");
        jdbc.update(event, campaign, bouncer, "bounce");
        long draft = draftCampaign(1);

        var overview = objectMapper.readTree(mvc.perform(get("/api/analytics/campaigns/{id}/overview", campaign)
                .with(authentication(ADMIN))).andReturn().getResponse().getContentAsString());
        var single = objectMapper.readTree(mvc.perform(get("/api/campaigns/{id}", campaign)
                .with(authentication(ADMIN))).andReturn().getResponse().getContentAsString());
        var list = objectMapper.readTree(mvc.perform(get("/api/campaigns").param("size", "1000")
                .with(authentication(ADMIN))).andReturn().getResponse().getContentAsString()).get("content");
        var listed = new HashMap<Long, com.fasterxml.jackson.databind.JsonNode>();
        list.forEach(c -> listed.put(c.get("id").asLong(), c));

        for (var shown : List.of(single, listed.get(campaign))) {
            assertThat(shown.get("totalDelivered").asInt()).as("sent minus the bounced recipient")
                    .isEqualTo(overview.get("totalDelivered").asInt()).isEqualTo(3);
            assertThat(shown.get("totalBounced").asInt()).isEqualTo(overview.get("totalBounced").asInt()).isEqualTo(2);
            assertThat(shown.get("totalOpened").asInt()).isEqualTo(overview.get("totalOpened").asInt()).isEqualTo(2);
            assertThat(shown.get("totalClicked").asInt()).isEqualTo(overview.get("totalClicked").asInt()).isEqualTo(1);
            assertThat(shown.get("totalComplained").asInt()).isEqualTo(overview.get("totalComplaints").asInt()).isEqualTo(1);
            assertThat(shown.get("totalUnsubscribed").asInt())
                    .isEqualTo(overview.get("totalUnsubscribed").asInt()).isEqualTo(1);
        }
        var unsent = listed.get(draft);
        assertThat(unsent.get("totalOpened").asInt()).as("a campaign without events shows zeros, not null").isZero();
        assertThat(unsent.get("totalDelivered").isNull()).isFalse();
    }

    /** One recipient bounces twice for the same email: a transient bounce, then a permanent one. */
    @Test
    void overviewCountsABouncedRecipientOnce() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Bounced', 'S', 'F', 'f@example.test', 'sent', 4) returning id", Long.class);
        long bounced = recipient("bounced").getId();
        String event = "insert into tracking_events (campaign_id, recipient_id, event_type) values (?, ?, 'bounce')";
        jdbc.update(event, campaign, bounced);
        jdbc.update(event, campaign, bounced);

        var response = mvc.perform(get("/api/analytics/campaigns/{id}/overview", campaign).with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        var overview = objectMapper.readTree(response.getContentAsString());
        assertThat(overview.get("totalBounced").asInt()).as("every bounce event").isEqualTo(2);
        assertThat(overview.get("uniqueBounces").asInt()).isEqualTo(1);
        assertThat(overview.get("bounceRate").asDouble()).as("one of four sent").isEqualTo(25.0);
        assertThat(overview.get("totalDelivered").asInt())
                .as("without delivery events: sent minus bounced recipients, not bounce events").isEqualTo(3);
    }

    /** SNS delivers one recipient's delivery notification twice. */
    @Test
    void overviewCountsADeliveredRecipientOnce() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Delivered', 'S', 'F', 'f@example.test', 'sent', 4) returning id", Long.class);
        long twice = recipient("twice").getId();
        long once = recipient("once").getId();
        String event = "insert into tracking_events (campaign_id, recipient_id, event_type) values (?, ?, ?)";
        jdbc.update(event, campaign, twice, "delivery");
        jdbc.update(event, campaign, twice, "delivery");
        jdbc.update(event, campaign, once, "delivery");
        jdbc.update(event, campaign, once, "open");

        var response = mvc.perform(get("/api/analytics/campaigns/{id}/overview", campaign).with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        var overview = objectMapper.readTree(response.getContentAsString());
        assertThat(overview.get("totalDelivered").asInt()).as("two recipients, not three events").isEqualTo(2);
        assertThat(overview.get("openRate").asDouble()).as("one opener of two delivered").isEqualTo(50.0);
    }

    /** The early recipient opens at 10:15, again in the same hour, and again at 11:20. */
    @Test
    void timelineCountsEachOpenerOnceInTheHourOfTheirFirstOpen() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Timeline', 'S', 'F', 'f@example.test', 'sent', 2) returning id", Long.class);
        long early = recipient("early").getId();
        long late = recipient("late").getId();
        Instant ten = Instant.parse("2026-12-01T10:15:00Z");
        Instant eleven = Instant.parse("2026-12-01T11:20:00Z");
        String event = "insert into tracking_events (campaign_id, recipient_id, event_type, created_at) values (?, ?, 'open', ?)";
        jdbc.update(event, campaign, early, utc(ten));
        jdbc.update(event, campaign, early, utc(ten.plusSeconds(60)));
        jdbc.update(event, campaign, early, utc(eleven));
        jdbc.update(event, campaign, late, utc(eleven));

        var response = mvc.perform(get("/api/analytics/campaigns/{id}/timeline", campaign).with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        var points = objectMapper.readTree(response.getContentAsString());
        assertThat(points).hasSize(2);
        assertThat(points.get(0).get("period").asText()).isEqualTo("2026-12-01T10:00:00Z");
        assertThat(points.get(0).get("opens").asInt()).isEqualTo(2);
        assertThat(points.get(0).get("uniqueOpens").asInt()).isEqualTo(1);
        assertThat(points.get(1).get("period").asText()).isEqualTo("2026-12-01T11:00:00Z");
        assertThat(points.get(1).get("opens").asInt()).isEqualTo(2);
        assertThat(points.get(1).get("uniqueOpens").asInt()).as("only the late opener is new in this hour").isEqualTo(1);
    }

    /** The early recipient clicks at 10:15, a second link in the same hour, and again at 11:20. */
    @Test
    void timelineCountsEachClickerOnceInTheHourOfTheirFirstClick() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Clicks', 'S', 'F', 'f@example.test', 'sent', 2) returning id", Long.class);
        long early = recipient("early").getId();
        long late = recipient("late").getId();
        Instant ten = Instant.parse("2026-12-01T10:15:00Z");
        Instant eleven = Instant.parse("2026-12-01T11:20:00Z");
        String event = "insert into tracking_events (campaign_id, recipient_id, event_type, created_at) values (?, ?, ?, ?)";
        jdbc.update(event, campaign, early, "open", utc(ten));
        jdbc.update(event, campaign, early, "click", utc(ten));
        jdbc.update(event, campaign, early, "click", utc(ten.plusSeconds(60)));
        jdbc.update(event, campaign, early, "click", utc(eleven));
        jdbc.update(event, campaign, late, "click", utc(eleven));

        var response = mvc.perform(get("/api/analytics/campaigns/{id}/timeline", campaign).with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        var points = objectMapper.readTree(response.getContentAsString());
        assertThat(points).hasSize(2);
        assertThat(points.get(0).get("clicks").asInt()).isEqualTo(2);
        assertThat(points.get(0).get("uniqueClicks").asInt()).isEqualTo(1);
        assertThat(points.get(0).get("uniqueOpens").asInt()).as("clicks don't count as opens here").isEqualTo(1);
        assertThat(points.get(1).get("clicks").asInt()).isEqualTo(2);
        assertThat(points.get(1).get("uniqueClicks").asInt()).as("only the late clicker is new in this hour").isEqualTo(1);
        assertThat(points.get(1).get("uniqueOpens").asInt()).isZero();
    }

    /** The early recipient confirms the unsubscribe at 10:15, again in the same hour, and again at 11:20. */
    @Test
    void timelineCountsEachUnsubscriberOnceInTheHourOfTheirFirstUnsubscribe() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Unsubs', 'S', 'F', 'f@example.test', 'sent', 2) returning id", Long.class);
        long early = recipient("early").getId();
        long late = recipient("late").getId();
        Instant ten = Instant.parse("2026-12-01T10:15:00Z");
        Instant eleven = Instant.parse("2026-12-01T11:20:00Z");
        String event = "insert into tracking_events (campaign_id, recipient_id, event_type, created_at) values (?, ?, 'unsubscribe', ?)";
        jdbc.update(event, campaign, early, utc(ten));
        jdbc.update(event, campaign, early, utc(ten.plusSeconds(60)));
        jdbc.update(event, campaign, early, utc(eleven));
        jdbc.update(event, campaign, late, utc(eleven));

        var response = mvc.perform(get("/api/analytics/campaigns/{id}/timeline", campaign).with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        var points = objectMapper.readTree(response.getContentAsString());
        assertThat(points).hasSize(2);
        assertThat(points.get(0).get("unsubscribes").asInt()).isEqualTo(2);
        assertThat(points.get(0).get("uniqueUnsubscribes").asInt()).isEqualTo(1);
        assertThat(points.get(1).get("unsubscribes").asInt()).isEqualTo(2);
        assertThat(points.get(1).get("uniqueUnsubscribes").asInt())
                .as("only the late unsubscriber is new in this hour").isEqualTo(1);
    }

    /** One recipient opens twice on their phone and later on a computer; another opens once on their phone. */
    @Test
    void deviceBreakdownCountsEachOpenerOncePerDevice() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Devices', 'S', 'F', 'f@example.test', 'sent', 2) returning id", Long.class);
        long both = recipient("both").getId();
        long mobileOnly = recipient("mobile").getId();
        String event = "insert into tracking_events (campaign_id, recipient_id, event_type, device_type) values (?, ?, 'open', ?)";
        jdbc.update(event, campaign, both, "Mobile");
        jdbc.update(event, campaign, both, "Mobile");
        jdbc.update(event, campaign, both, "Desktop");
        jdbc.update(event, campaign, mobileOnly, "Mobile");

        var response = mvc.perform(get("/api/analytics/campaigns/{id}/devices", campaign).with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        Map<String, com.fasterxml.jackson.databind.JsonNode> byDevice = new HashMap<>();
        objectMapper.readTree(response.getContentAsString()).forEach(d -> byDevice.put(d.get("deviceType").asText(), d));
        assertThat(byDevice).containsOnlyKeys("Mobile", "Desktop");
        assertThat(byDevice.get("Mobile").get("opens").asInt()).isEqualTo(3);
        assertThat(byDevice.get("Mobile").get("uniqueOpens").asInt()).isEqualTo(2);
        assertThat(byDevice.get("Desktop").get("opens").asInt()).isEqualTo(1);
        assertThat(byDevice.get("Desktop").get("uniqueOpens").asInt()).as("also counted on Mobile").isEqualTo(1);
        assertThat(byDevice.get("Mobile").get("percentage").asDouble()).as("2 of 3 people-on-devices").isEqualTo(66.67);
        assertThat(byDevice.get("Desktop").get("percentage").asDouble()).isEqualTo(33.33);
    }

    /**
     * One person opens five times and clicks once on Desktop, and two people engage once each on Mobile. By events
     * Desktop would take 75%; by people Mobile takes two thirds.
     */
    @Test
    void devicePercentagesAreSharesOfPeopleNotEvents() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Shares', 'S', 'F', 'f@example.test', 'sent', 3) returning id", Long.class);
        long busy = recipient("busy").getId();
        long a = recipient("a").getId();
        long b = recipient("b").getId();
        String event = "insert into tracking_events (campaign_id, recipient_id, event_type, device_type) values (?, ?, ?, ?)";
        for (int i = 0; i < 5; i++) jdbc.update(event, campaign, busy, "open", "Desktop");
        jdbc.update(event, campaign, busy, "click", "Desktop");
        jdbc.update(event, campaign, a, "open", "Mobile");
        jdbc.update(event, campaign, b, "click", "Mobile");

        var response = mvc.perform(get("/api/analytics/campaigns/{id}/devices", campaign).with(authentication(ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(200);
        Map<String, Double> shares = new HashMap<>();
        objectMapper.readTree(response.getContentAsString())
                .forEach(d -> shares.put(d.get("deviceType").asText(), d.get("percentage").asDouble()));
        assertThat(shares).as("2 people on Mobile, 1 on Desktop; by events it would be 25 / 75")
                .containsEntry("Mobile", 66.67).containsEntry("Desktop", 33.33);
    }

    private static final AtomicInteger SEQ = new AtomicInteger();

    private Template template() {
        Template t = new Template();
        t.setName("T" + SEQ.incrementAndGet());
        t.setHtmlContent("<html><body>Hi {{first_name}} <a href=\"https://example.com\">go</a></body></html>");
        return templateRepository.save(t);
    }

    private Recipient recipient(String tag) {
        Recipient r = new Recipient();
        r.setEmail(tag + "-" + SEQ.incrementAndGet() + "-" + System.nanoTime() + "@it.test");
        r.setFirstName("First");
        r.setStatus(RecipientStatus.active);
        return recipientRepository.save(r);
    }

    private RecipientList listWith(int recipients) {
        RecipientList list = new RecipientList();
        list.setName("L" + SEQ.incrementAndGet());
        list.setRecipientCount(recipients);
        list = listRepository.save(list);
        for (int i = 0; i < recipients; i++) {
            addMember(list, recipient("r"));
        }
        return list;
    }

    private void addMember(RecipientList list, Recipient r) {
        RecipientListMemberId mid = new RecipientListMemberId();
        mid.setRecipientListId(list.getId());
        mid.setRecipientId(r.getId());
        RecipientListMember m = new RecipientListMember();
        m.setId(mid);
        m.setRecipientList(list);
        m.setRecipient(r);
        memberRepository.save(m);
    }

    private long draftCampaign(int recipients) {
        CampaignRequest req = new CampaignRequest();
        req.setName("C" + SEQ.incrementAndGet());
        req.setSubjectLine("Hello");
        req.setFromName("Team");
        req.setFromEmail("team@example.test");
        req.setTemplateId(template().getId());
        req.setRecipientListIds(List.of(listWith(recipients).getId()));
        return campaignService.createCampaign(req).getId();
    }

    /** A draft campaign to one recipient whose template is {@code html}. */
    private long draftCampaignWithHtml(String html) {
        long id = draftCampaign(1);
        jdbc.update("update templates set html_content = ? where id = (select template_id from campaigns where id = ?)",
                html, id);
        return id;
    }

    /** The click-tracking links in a sent email, in order. */
    private static List<String> trackedLinks(String html) {
        List<String> links = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("href=\"([^\"]*/track/click/[^\"]*)\"").matcher(html);
        while (m.find()) links.add(m.group(1));
        return links;
    }

    private long sentCampaign(int recipients) {
        long id = draftCampaign(recipients);
        sendingService.sendCampaign(id);
        return id;
    }

    /** Runs the worker until nothing is left to send, letting retry back-offs expire immediately. */
    private void drainQueue() {
        for (int i = 0; i < 20; i++) {
            jdbc.update("update email_queue set locked_until = null where status = 'pending'");
            if (jdbc.queryForObject("select count(*) from email_queue where status in ('pending', 'sending')",
                    Integer.class) == 0) return;
            worker.processEmailBatch();
        }
    }

    /** As the app stores it: Hibernate writes instants into TIMESTAMP columns as UTC wall-clock time. */
    private static java.sql.Timestamp utc(Instant instant) {
        return java.sql.Timestamp.valueOf(java.time.LocalDateTime.ofInstant(instant, java.time.ZoneOffset.UTC));
    }

    private String campaignStatus(long id) {
        return jdbc.queryForObject("select status from campaigns where id = ?", String.class, id);
    }

    private Map<String, Object> job(long campaignId) {
        return jdbc.queryForMap("select status, sent_count, failed_count, skipped_count from campaign_jobs where campaign_id = ?",
                campaignId);
    }

    private int countQueue(long campaignId, String status) {
        return jdbc.queryForObject("select count(*) from email_queue where campaign_id = ? and status = ?",
                Integer.class, campaignId, status);
    }
}
