package com.mailengine.mailengine.worker;

import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.service.EmailSender;
import com.mailengine.mailengine.service.TrackingUrls;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Sends queued campaign emails in batches.
 *
 * <p>Each cycle claims a batch, sends every email outside any transaction (provider calls can be slow), and
 * records each result in its own short transaction via {@link EmailQueueStore}. A batch can hold emails of
 * several campaigns, so results are counted per campaign.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmailSenderWorker {

    private final EmailQueueStore store;
    /** The @Primary sender: CompositeEmailSender (Resend → SES → SMTP), or MockEmailSender in mock-email. */
    private final EmailSender emailSender;
    private final TrackingUrls trackingUrls;

    @Value("${app.sending.batch-size:20}")
    private int batchSize;

    /** Caps how fast emails go out; null (as in unit tests) means no cap. */
    private Bucket sendRate;

    /**
     * Emails per second the worker may send ({@code app.sending.rate-per-second}, default 14: SES's default
     * production limit; 1 in the SES sandbox). Going faster only gets throttling errors back, which turn into
     * retries and failures. A Bucket4j token bucket that refills every second; 0 or less turns the cap off.
     */
    @Value("${app.sending.rate-per-second:14}")
    void setRatePerSecond(long ratePerSecond) {
        sendRate = ratePerSecond <= 0 ? null : Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(ratePerSecond).refillGreedy(ratePerSecond, Duration.ofSeconds(1)).build())
                .build();
    }

    /**
     * Claims a batch and sends it. fixedDelay: the next cycle starts {@code app.sending.delay-ms} after this one
     * ends, so cycles never overlap.
     *
     * <p>Before every email the worker checks that its campaign isn't paused and that the recipient hasn't opted
     * out, so a pause or an opt-out takes effect mid-batch. When shutting down, it hands the rest of the batch back
     * so the next worker sends them straight away. Only final failures count as failed; earlier ones are retried.
     */
    @Scheduled(fixedDelayString = "${app.sending.delay-ms:3000}")
    public void processEmailBatch() {
        List<EmailQueue> batch = store.claimBatch(batchSize);
        if (batch.isEmpty()) return;

        Map<Long, int[]> resultsByCampaign = new LinkedHashMap<>();
        Set<Long> paused = new HashSet<>();
        for (int i = 0; i < batch.size(); i++) {
            EmailQueue queued = batch.get(i);
            Long campaignId = queued.getCampaign() == null ? null : queued.getCampaign().getId();

            if (campaignId != null && (paused.contains(campaignId) || store.isPaused(campaignId))) {
                paused.add(campaignId);
                store.release(queued.getId());
                continue;
            }

            int[] tally = resultsByCampaign.computeIfAbsent(campaignId, id -> new int[3]);
            if (!store.stillEligible(queued)) {
                store.markSkipped(queued.getId(), "Recipient opted out after the campaign was queued");
                tally[2]++;
                continue;
            }

            if (!awaitSendSlot()) {
                batch.subList(i, batch.size()).forEach(rest -> store.release(rest.getId()));
                break;
            }
            String messageId = send(queued);
            if (messageId != null) {
                store.markSent(queued.getId(), messageId);
                tally[0]++;
            } else if (store.markFailed(queued.getId(), "Email sender rejected the message")) {
                tally[1]++;
            }
        }

        resultsByCampaign.forEach((campaignId, tally) -> {
            if (campaignId != null) store.recordProgress(campaignId, tally[0], tally[1], tally[2]);
        });
        log.info("Worker batch done: {} claimed, campaigns {}, paused {}", batch.size(),
                resultsByCampaign.keySet(), paused);
    }

    /** Waits until the send rate allows one more email; false if interrupted (the app is stopping). */
    private boolean awaitSendSlot() {
        if (sendRate == null) return true;
        try {
            sendRate.asBlocking().consume(1);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** A sender that throws is treated like one that refused: the email is retried. */
    private String send(EmailQueue queued) {
        try {
            return emailSender.send(queued.getToEmail(), queued.getFromName(), queued.getFromEmail(),
                    queued.getSubjectLine(), queued.getHtmlContent(), unsubscribeHeaders(queued));
        } catch (RuntimeException e) {
            log.error("Sending email {} failed: {}", queued.getId(), e.getMessage());
            return null;
        }
    }

    /**
     * One-click unsubscribe (RFC 8058), which Gmail and Yahoo require of bulk senders: the mail client shows an
     * "Unsubscribe" button that POSTs to the URL.
     */
    private Map<String, String> unsubscribeHeaders(EmailQueue queued) {
        if (queued.getUnsubToken() == null) return Map.of();
        return Map.of(
                "List-Unsubscribe", "<" + trackingUrls.unsubscribeUrl(queued.getUnsubToken()) + ">",
                "List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
    }
}
