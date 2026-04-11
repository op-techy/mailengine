package com.mailengine.mailengine.worker;

import com.mailengine.mailengine.entity.CampaignJob;
import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.entity.enums.JobStatus;
import com.mailengine.mailengine.entity.enums.QueueStatus;
import com.mailengine.mailengine.repository.CampaignJobRepository;
import com.mailengine.mailengine.repository.EmailQueueRepository;
import com.mailengine.mailengine.service.EmailSender;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Background worker that picks up pending emails from the queue and sends them.
 *
 * <p>Think of this as a warehouse worker standing at a conveyor belt. Every few
 * seconds they grab a batch of parcels (queued emails), ship each one via
 * {@link EmailSender}, and mark each as sent or failed. They keep working
 * until the belt (queue) is empty.
 *
 * <p>The {@code @Scheduled} annotation triggers {@link #processEmailBatch()}
 * automatically every {@code app.sending.delay-ms} milliseconds (default 3s).
 * This requires {@code @EnableScheduling} on
 * {@link com.mailengine.mailengine.MailengineApplication}.
 *
 * <p><strong>Concurrency safety:</strong> The {@code claimBatch()} method uses
 * {@code SELECT ... FOR UPDATE SKIP LOCKED}. This means multiple worker instances
 * can run simultaneously (e.g. in a scaled deployment) without ever processing
 * the same email twice — like two cashiers each serving different customers from
 * the same queue.
 *
 * <p><strong>Transaction design:</strong> Each step (claim, markAsSent, markAsFailed,
 * updateCounts) runs in its own {@code REQUIRES_NEW} transaction so that:
 * <ul>
 *   <li>The batch claim lock is released quickly, not held for the duration of all
 *       SES calls (which could take seconds).</li>
 *   <li>A failure on one email doesn't roll back the entire batch.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmailSenderWorker {

    private final EmailQueueRepository emailQueueRepository;
    private final CampaignJobRepository campaignJobRepository;
    /** CompositeEmailSender is injected here — tries SES first, falls back to SMTP. */
    private final EmailSender emailSender;

    /** How many emails to claim per cycle (configurable via {@code app.sending.batch-size}). */
    @Value("${app.sending.batch-size:20}")
    private int batchSize;

    /**
     * Main sending loop — runs every {@code app.sending.delay-ms} milliseconds.
     *
     * <p>Uses {@code fixedDelay} (not {@code fixedRate}) so there is always a gap
     * between the end of one run and the start of the next. If a batch takes 10
     * seconds, we wait another 3 before starting again — runs never stack up.
     */
    @Scheduled(fixedDelayString = "${app.sending.delay-ms:3000}")
    public void processEmailBatch() {
        // Step 1: Claim a batch of pending emails (inside its own transaction)
        List<EmailQueue> batch = claimBatch();
        if (batch.isEmpty()) return; // Nothing to do — exit quietly

        log.info("Worker claimed {} emails for processing", batch.size());
        int sentCount = 0;
        int failedCount = 0;

        for (EmailQueue queued : batch) {
            // Check if the campaign was paused by the user before sending each email
            if (isCampaignPaused(queued)) {
                log.info("Campaign {} is paused — skipping remaining batch",
                        queued.getCampaign().getId());
                break;
            }

            // Step 2: Send the email (outside a transaction — SES calls can take hundreds of ms)
            String messageId = emailSender.send(
                    queued.getToEmail(),
                    queued.getFromName(),
                    queued.getFromEmail(),
                    queued.getSubjectLine(),
                    queued.getHtmlContent()
            );

            // Step 3: Record the result in its own small transaction
            if (messageId != null) {
                markAsSent(queued.getId(), messageId); // stores the SES messageId for webhook matching
                sentCount++;
            } else {
                markAsFailed(queued.getId(), "Email sender rejected the message");
                failedCount++;
            }
        }

        // Step 4: Update the campaign_job progress counters
        if (sentCount > 0 || failedCount > 0) {
            updateJobCounts(batch, sentCount, failedCount);
        }

        log.info("Worker batch complete — sent: {}, failed: {}", sentCount, failedCount);
    }

    /**
     * Claims a batch of pending emails using {@code SELECT ... FOR UPDATE SKIP LOCKED}.
     *
     * <p>{@code REQUIRES_NEW} ensures this runs in a fresh transaction. The row
     * locks are held only for the duration of this method, then released on commit.
     * This prevents other workers from claiming the same rows while keeping
     * lock hold time to a minimum.
     *
     * @return list of claimed {@link EmailQueue} rows, marked as {@code sending}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<EmailQueue> claimBatch() {
        List<EmailQueue> batch = emailQueueRepository.claimBatch(batchSize);
        for (EmailQueue entry : batch) {
            entry.setStatus(QueueStatus.sending);
            // Lock for 10 minutes — if this worker crashes, another can retry after expiry
            entry.setLockedUntil(Instant.now().plusSeconds(600));
        }
        emailQueueRepository.saveAll(batch);
        return batch;
    }

    /**
     * Marks a single email as successfully sent and stores the SES messageId.
     *
     * <p>The messageId is later used by the SES webhook controller to match
     * bounce/complaint/delivery events back to this specific queued email.
     *
     * @param queueId   the database ID of the email queue row
     * @param messageId the SES or SMTP message ID returned by the sender
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAsSent(Long queueId, String messageId) {
        emailQueueRepository.findById(queueId).ifPresent(entry -> {
            entry.setStatus(QueueStatus.sent);
            entry.setSentAt(Instant.now());
            entry.setMessageId(messageId);
            emailQueueRepository.save(entry);
        });
    }

    /**
     * Marks a single email as failed and schedules a retry if attempts remain.
     *
     * <p>After 3 failed attempts, the row is permanently marked as {@code failed}.
     * Before that, it is reset to {@code pending} with a backoff delay:
     * <ul>
     *   <li>Attempt 1 failed → retry after 2 minutes</li>
     *   <li>Attempt 2 failed → retry after 4 minutes</li>
     *   <li>Attempt 3 failed → permanently failed, no more retries</li>
     * </ul>
     *
     * @param queueId      the database ID of the email queue row
     * @param errorMessage the failure reason to store for debugging
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAsFailed(Long queueId, String errorMessage) {
        emailQueueRepository.findById(queueId).ifPresent(entry -> {
            entry.setAttempts(entry.getAttempts() + 1);
            entry.setErrorMessage(errorMessage);

            if (entry.getAttempts() >= 3) {
                // Exhausted retries — permanently failed
                entry.setStatus(QueueStatus.failed);
                entry.setLockedUntil(null);
            } else {
                // Reset to pending with exponential backoff (2 min × attempt count)
                entry.setStatus(QueueStatus.pending);
                entry.setLockedUntil(Instant.now().plusSeconds(120L * entry.getAttempts()));
            }
            emailQueueRepository.save(entry);
        });
    }

    /**
     * Atomically increments the campaign job's sent/failed counters after a batch.
     *
     * <p>Uses {@code @Modifying} queries (increment by N in SQL) rather than
     * read-modify-write in Java to prevent race conditions when multiple workers
     * run concurrently.
     *
     * <p>Also detects when all emails have been processed and marks the job as
     * {@code completed} so the frontend polling stops.
     *
     * @param batch      the batch just processed (used to identify the campaign)
     * @param sentCount  how many were successfully sent in this batch
     * @param failedCount how many failed permanently in this batch
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void updateJobCounts(List<EmailQueue> batch, int sentCount, int failedCount) {
        if (batch.isEmpty()) return;

        // All emails in a batch belong to the same campaign
        Long campaignId = batch.get(0).getCampaign().getId();

        // Use atomic SQL increments to avoid race conditions with concurrent workers
        if (sentCount   > 0) campaignJobRepository.incrementSentCount(campaignId, sentCount);
        if (failedCount > 0) campaignJobRepository.incrementFailedCount(campaignId, failedCount);

        // Check if the campaign is now fully complete
        long remainingPending = emailQueueRepository
                .countByCampaignIdAndStatus(campaignId, QueueStatus.pending);

        if (remainingPending == 0) {
            Optional<CampaignJob> jobOpt = campaignJobRepository.findByCampaignId(campaignId);
            jobOpt.ifPresent(job -> {
                // Only mark complete if still processing (not paused or cancelled)
                if (job.getStatus() == JobStatus.processing) {
                    job.setStatus(JobStatus.completed);
                    job.setCompletedAt(Instant.now());
                    campaignJobRepository.save(job);
                    log.info("Campaign {} sending complete — all emails processed.", campaignId);
                }
            });
        }
    }

    /**
     * Checks whether the campaign for a given queue entry has been paused by the user.
     * Called before each email in a batch so pauses take effect mid-batch.
     *
     * @param queued the email queue entry being processed
     * @return {@code true} if the campaign job status is {@code paused}
     */
    private boolean isCampaignPaused(EmailQueue queued) {
        if (queued.getCampaign() == null) return false;
        return campaignJobRepository
                .findByCampaignId(queued.getCampaign().getId())
                .map(job -> job.getStatus() == JobStatus.paused)
                .orElse(false);
    }
}
