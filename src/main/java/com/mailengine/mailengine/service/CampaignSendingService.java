package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.response.JobStatusResponse;
import com.mailengine.mailengine.entity.*;
import com.mailengine.mailengine.entity.enums.*;
import com.mailengine.mailengine.exception.ConflictException;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.regex.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class CampaignSendingService {

    private final CampaignRepository campaignRepository;
    private final CampaignJobRepository campaignJobRepository;
    private final CampaignRecipientListRepository campaignRecipientListRepository;
    private final RecipientListMemberRepository recipientListMemberRepository;
    private final EmailQueueRepository emailQueueRepository;
    private final EmailSender emailSender;
    private final SuppressionService suppressionService;
    private final TrackingUrls trackingUrls;

    // ─────────────────────────────────────────────────────────────────────────────
    // SEND PIPELINE
    // ─────────────────────────────────────────────────────────────────────────────

    @Transactional
    public void sendCampaign(Long campaignId) {
        Campaign campaign = findCampaignOrThrow(campaignId);
        if (campaign.getStatus() != CampaignStatus.draft
                && campaign.getStatus() != CampaignStatus.scheduled) {
            throw new ConflictException(
                    "Campaign cannot be sent. Current status: " + campaign.getStatus());
        }

        if (campaign.getTemplate() == null) {
            throw new ConflictException(
                    "Campaign has no template. Assign one before sending.");
        }
        String templateHtml = campaign.getTemplate().getHtmlContent();

        List<Recipient> recipients = collectEligibleRecipients(campaign);
        if (recipients.isEmpty()) {
            throw new ConflictException(
                    "No eligible recipients. Everyone may be unsubscribed or suppressed.");
        }
        log.info("Campaign {}: {} eligible recipients", campaignId, recipients.size());

        List<EmailQueue> queueEntries = new ArrayList<>();
        for (Recipient recipient : recipients) {
            String pixelToken = UUID.randomUUID().toString();
            String clickToken = UUID.randomUUID().toString();
            String unsubToken = UUID.randomUUID().toString();

            String personalised = personaliseHtml(
                    templateHtml, recipient, pixelToken, clickToken, unsubToken);

            EmailQueue entry = new EmailQueue();
            entry.setCampaign(campaign);
            entry.setRecipient(recipient);
            entry.setToEmail(recipient.getEmail());
            entry.setHtmlContent(personalised);
            entry.setSubjectLine(campaign.getSubjectLine());
            entry.setFromName(campaign.getFromName());
            entry.setFromEmail(campaign.getFromEmail());
            entry.setStatus(QueueStatus.pending);
            entry.setAttempts(0);
            entry.setPixelToken(pixelToken);
            entry.setClickToken(clickToken);
            entry.setUnsubToken(unsubToken);

            queueEntries.add(entry);
        }

        emailQueueRepository.saveAll(queueEntries);

        campaign.setStatus(CampaignStatus.sending);
        campaign.setSentAt(Instant.now());
        campaign.setTotalRecipients(recipients.size());
        campaign.setTotalSent(0);
        campaignRepository.save(campaign);

        CampaignJob job = new CampaignJob();
        job.setCampaign(campaign);
        job.setStatus(JobStatus.processing);
        job.setTotalEmails(recipients.size());
        job.setQueuedCount(recipients.size());
        job.setSentCount(0);
        job.setFailedCount(0);
        job.setSkippedCount(0);
        job.setStartedAt(Instant.now());
        campaignJobRepository.save(job);

        log.info("Campaign {}: {} emails queued, job created.", campaignId, recipients.size());
    }

    @Transactional
    public void sendTestEmail(Long campaignId, List<String> testEmails) {
        Campaign campaign = findCampaignOrThrow(campaignId);
        if (campaign.getTemplate() == null) {
            throw new ConflictException("Campaign has no template assigned.");
        }

        String previewHtml = campaign.getTemplate().getHtmlContent()
                .replace("{{first_name}}", "[First Name]")
                .replace("{{last_name}}", "[Last Name]")
                .replace("{{email}}", "[Email]")
                .replace("{{company}}", "[Company]")
                .replace("{{unsubscribe_url}}", "#");

        String subject = "[TEST] " + campaign.getSubjectLine();

        for (String toEmail : testEmails) {
            String messageId = emailSender.send(
                    toEmail,
                    campaign.getFromName(),
                    campaign.getFromEmail(),
                    subject,
                    previewHtml
            );
            log.info("Test email to {}: messageId={}", toEmail, messageId);
        }
    }

    /**
     * Marks a scheduled campaign that could not be sent as failed. Only changes it if it is still 'scheduled',
     * so a campaign someone sent by hand in the meantime is left alone.
     */
    @Transactional
    public void markScheduledCampaignFailed(Long campaignId) {
        campaignRepository.updateStatusIf(campaignId, CampaignStatus.scheduled, CampaignStatus.failed);
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // JOB STATUS
    // ─────────────────────────────────────────────────────────────────────────────

    public JobStatusResponse getJobStatus(Long campaignId) {
        CampaignJob job = campaignJobRepository.findByCampaignId(campaignId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No job found for campaign: " + campaignId));

        int skipped = job.getSkippedCount() != null ? job.getSkippedCount() : 0;
        int processed = job.getSentCount() + job.getFailedCount() + skipped;
        int total = job.getTotalEmails() != null ? job.getTotalEmails() : 0;
        int progress = total > 0 ? (int) Math.round((processed * 100.0) / total) : 0;

        return JobStatusResponse.builder()
                .status(job.getStatus())
                .totalEmails(total)
                .sentCount(job.getSentCount())
                .failedCount(job.getFailedCount())
                .skippedCount(skipped)
                .progress(progress)
                .startedAt(job.getStartedAt())
                .completedAt(job.getCompletedAt())
                .estimatedSecondsRemaining(estimateEta(job, processed, total))
                .build();
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // PAUSE AND RESUME
    // ─────────────────────────────────────────────────────────────────────────────

    @Transactional
    public void pauseCampaign(Long campaignId) {
        CampaignJob job = campaignJobRepository.findByCampaignId(campaignId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No job found for campaign: " + campaignId));

        if (job.getStatus() != JobStatus.processing) {
            throw new ConflictException(
                    "Only a processing campaign can be paused. Current status: " + job.getStatus());
        }

        job.setStatus(JobStatus.paused);
        campaignJobRepository.save(job);
        log.info("Campaign {} paused.", campaignId);
    }

    @Transactional
    public void resumeCampaign(Long campaignId) {
        CampaignJob job = campaignJobRepository.findByCampaignId(campaignId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No job found for campaign: " + campaignId));

        if (job.getStatus() != JobStatus.paused) {
            throw new ConflictException(
                    "Only a paused campaign can be resumed. Current status: " + job.getStatus());
        }

        job.setStatus(JobStatus.processing);
        campaignJobRepository.save(job);
        log.info("Campaign {} resumed.", campaignId);
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // PRIVATE HELPERS
    // ─────────────────────────────────────────────────────────────────────────────

    private List<Recipient> collectEligibleRecipients(Campaign campaign) {
        List<CampaignRecipientList> campaignLists =
                campaignRecipientListRepository.findByCampaignId(campaign.getId());

        Set<String> seenEmails = new HashSet<>();
        List<Recipient> eligible = new ArrayList<>();

        for (CampaignRecipientList crl : campaignLists) {
            List<RecipientListMember> members =
                    recipientListMemberRepository.findByRecipientListId(
                            crl.getRecipientList().getId());

            for (RecipientListMember member : members) {
                Recipient r = member.getRecipient();
                String email = r.getEmail().toLowerCase();

                if (seenEmails.contains(email)) continue;
                if (r.getStatus() != RecipientStatus.active) continue;
                if (suppressionService.isSuppressed(email)) continue;

                seenEmails.add(email);
                eligible.add(r);
            }
        }
        return eligible;
    }

    private String personaliseHtml(String html, Recipient recipient,
                                   String pixelToken, String clickToken, String unsubToken) {
        String result = html;
        result = replaceMergeTags(result, recipient);
        result = rewriteLinksForClickTracking(result, clickToken);
        result = injectUnsubscribeUrl(result, unsubToken);
        result = injectTrackingPixel(result, pixelToken);
        return result;
    }

    /** Recipient data comes from imports, so it is HTML-escaped: it must never add markup or links to the email. */
    private String replaceMergeTags(String html, Recipient r) {
        return html
                .replace("{{first_name}}", escaped(r.getFirstName()))
                .replace("{{last_name}}", escaped(r.getLastName()))
                .replace("{{email}}", escaped(r.getEmail()))
                .replace("{{company}}", escaped(r.getCompany()));
    }

    private static String escaped(String value) {
        return value == null ? "" : HtmlUtils.htmlEscape(value);
    }

    private String rewriteLinksForClickTracking(String html, String clickToken) {
        Pattern pattern = Pattern.compile("href=[\"']([^\"']*)[\"']", Pattern.CASE_INSENSITIVE);
        Matcher matcher = pattern.matcher(html);
        StringBuffer result = new StringBuffer();

        while (matcher.find()) {
            String originalUrl = matcher.group(1);

            if (originalUrl.startsWith("mailto:")
                    || originalUrl.startsWith("#")
                    || originalUrl.startsWith("/track/")
                    || originalUrl.isBlank()) {
                matcher.appendReplacement(result, Matcher.quoteReplacement(matcher.group(0)));
                continue;
            }

            String encoded = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(originalUrl.getBytes(StandardCharsets.UTF_8));
            String trackedUrl = trackingUrls.clickUrl(clickToken, encoded);
            matcher.appendReplacement(result,
                    Matcher.quoteReplacement("href=\"" + trackedUrl + "\""));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private String injectUnsubscribeUrl(String html, String unsubToken) {
        String unsubUrl = trackingUrls.unsubscribeUrl(unsubToken);

        if (html.contains("{{unsubscribe_url}}")) {
            return html.replace("{{unsubscribe_url}}", unsubUrl);
        }

        String fallback = "<p style=\"text-align:center;font-size:12px;color:#999;\">"
                + "<a href=\"" + unsubUrl + "\">Unsubscribe</a></p>";
        return injectBeforeClosingBody(html, fallback);
    }

    private String injectTrackingPixel(String html, String pixelToken) {
        String pixelUrl = trackingUrls.pixelUrl(pixelToken);
        String pixelTag = "<img src=\"" + pixelUrl + "\" width=\"1\" height=\"1\" "
                + "alt=\"\" style=\"display:none;\" />";
        return injectBeforeClosingBody(html, pixelTag);
    }

    private String injectBeforeClosingBody(String html, String content) {
        int index = html.toLowerCase().lastIndexOf("</body>");
        if (index != -1) {
            return html.substring(0, index) + content + html.substring(index);
        }
        return html + content;
    }

    private Long estimateEta(CampaignJob job, int processed, int total) {
        if (job.getStartedAt() == null || processed == 0 || total == 0) return null;
        if (job.getStatus() != JobStatus.processing) return null;

        long elapsed = Instant.now().getEpochSecond() - job.getStartedAt().getEpochSecond();
        if (elapsed <= 0) return null;

        double rate = (double) processed / elapsed;
        if (rate <= 0) return null;

        return (long) Math.ceil((total - processed) / rate);
    }

    private Campaign findCampaignOrThrow(Long id) {
        return campaignRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Campaign not found: " + id));
    }
}