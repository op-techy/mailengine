package com.mailengine.mailengine.worker;

import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.service.EmailSender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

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

    @Value("${app.sending.batch-size:20}")
    private int batchSize;

    /** fixedDelay: the next cycle starts {@code app.sending.delay-ms} after this one ends, so cycles never overlap. */
    @Scheduled(fixedDelayString = "${app.sending.delay-ms:3000}")
    public void processEmailBatch() {
        List<EmailQueue> batch = store.claimBatch(batchSize);
        if (batch.isEmpty()) return;

        Map<Long, int[]> sentAndFailedByCampaign = new LinkedHashMap<>();
        Set<Long> paused = new HashSet<>();
        for (EmailQueue queued : batch) {
            Long campaignId = queued.getCampaign() == null ? null : queued.getCampaign().getId();

            // Checked before every email, so a pause takes effect mid-batch
            if (campaignId != null && (paused.contains(campaignId) || store.isPaused(campaignId))) {
                paused.add(campaignId);
                store.release(queued.getId());
                continue;
            }

            int[] tally = sentAndFailedByCampaign.computeIfAbsent(campaignId, id -> new int[2]);
            String messageId = send(queued);
            if (messageId != null) {
                store.markSent(queued.getId(), messageId);
                tally[0]++;
            } else if (store.markFailed(queued.getId(), "Email sender rejected the message")) {
                tally[1]++;   // only final failures count; earlier ones are retried
            }
        }

        sentAndFailedByCampaign.forEach((campaignId, tally) -> {
            if (campaignId != null) store.recordProgress(campaignId, tally[0], tally[1]);
        });
        log.info("Worker batch done: {} claimed, campaigns {}, paused {}", batch.size(),
                sentAndFailedByCampaign.keySet(), paused);
    }

    /** A sender that throws is treated like one that refused: the email is retried. */
    private String send(EmailQueue queued) {
        try {
            return emailSender.send(queued.getToEmail(), queued.getFromName(), queued.getFromEmail(),
                    queued.getSubjectLine(), queued.getHtmlContent());
        } catch (RuntimeException e) {
            log.error("Sending email {} failed: {}", queued.getId(), e.getMessage());
            return null;
        }
    }
}
