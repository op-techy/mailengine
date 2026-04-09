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

@Slf4j
@Component
@RequiredArgsConstructor
public class EmailSenderWorker {

    private final EmailQueueRepository emailQueueRepository;
    private final CampaignJobRepository campaignJobRepository;
    private final EmailSender emailSender; // uses whichever implementation is active (SES or Mock)

    // How many emails to claim per cycle – keep low so DB connections don't stay open too long
    @Value("${app.sending.batch-size:20}")
    private int batchSize;

    /**
     * Main sending loop – runs every 3 seconds automatically.
     *
     * Why fixedDelay and not fixedRate?
     * fixedDelay waits 3s AFTER the previous run finishes.
     * fixedRate fires every 3s regardless of how long the last run took.
     * fixedDelay is safer – if a batch takes 10s, we don't stack up overlapping runs.
     */
    @Scheduled(fixedDelayString = "${app.sending.delay-ms:3000}")
    public void processEmailBatch() {

        // Step 1: Claim a batch of pending emails inside its own transaction
        List<EmailQueue> batch = claimBatch();

        // Nothing to process – exit quietly without logging noise
        if (batch.isEmpty()) return;

        log.info("Worker claimed {} emails for processing", batch.size());

        int sentCount = 0;
        int failedCount = 0;

        // Step 2: Send each email – this happens OUTSIDE a transaction intentionally.
        // SES calls can take 100-500ms each. Holding a DB transaction open that long
        // would block other operations. Each status update gets its own transaction below.
        for (EmailQueue queued : batch) {

            // Check if this campaign has been paused before sending each email
            if (isCampaignPaused(queued)) {
                log.info("Campaign {} is paused – skipping remaining batch",
                        queued.getCampaign().getId());
                break;
            }

            String messageId = emailSender.send(
                    queued.getToEmail(),
                    queued.getFromName(),
                    queued.getFromEmail(),
                    queued.getSubjectLine(),
                    queued.getHtmlContent()
            );

            // Step 3: Mark each email individually – each gets its own small transaction
            if (messageId != null) {
                markAsSent(queued.getId(), messageId);
                sentCount++;
            } else {
                markAsFailed(queued.getId(), "Email sender rejected the message");
                failedCount++;
            }
        }

        // Step 4: Update the campaign_job progress counters in one go
        if (sentCount > 0 || failedCount > 0) {
            updateJobCounts(batch, sentCount, failedCount);
        }

        log.info("Worker batch complete – sent: {}, failed: {}", sentCount, failedCount);
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // TRANSACTION-ISOLATED METHODS
    // Each method below uses REQUIRES_NEW – meaning it always starts
    // a fresh transaction regardless of whether one already exists.
    // This keeps lock hold times minimal and prevents one failure
    // from rolling back the entire batch.
    // ─────────────────────────────────────────────────────────────────────────────

    /**
     * Claims a batch of pending emails using SELECT ... FOR UPDATE SKIP LOCKED.
     * REQUIRES_NEW ensures this runs in its own transaction so the lock
     * is held just long enough to read and mark the rows, then released.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<EmailQueue> claimBatch() {
        List<EmailQueue> batch = emailQueueRepository.claimBatch(batchSize);

        for (EmailQueue entry : batch) {
            // Mark as "sending" so other workers skip these rows
            entry.setStatus(QueueStatus.sending);
            // Lock for 10 minutes – if this worker crashes, another worker
            // can retry these emails after the lock expires
            entry.setLockedUntil(Instant.now().plusSeconds(600));
        }

        emailQueueRepository.saveAll(batch);
        return batch;
    }

    /**
     * Marks a single email as successfully sent.
     * REQUIRES_NEW ensures this commits independently – if it fails,
     * only this one row is affected, not the rest of the batch.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAsSent(Long queueId, String messageId) {
        emailQueueRepository.findById(queueId).ifPresent(entry -> {
            entry.setStatus(QueueStatus.sent);
            entry.setSentAt(Instant.now());
            entry.setMessageId(messageId);   // <-- store the SES message ID
            emailQueueRepository.save(entry);
        });
    }

    /**
     * Marks a single email as failed.
     * After 3 attempts the row stays as "failed" permanently.
     * Before that, it's reset to "pending" with a short backoff delay
     * so the next worker cycle can retry it.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAsFailed(Long queueId, String errorMessage) {
        emailQueueRepository.findById(queueId).ifPresent(entry -> {
            entry.setAttempts(entry.getAttempts() + 1);
            entry.setErrorMessage(errorMessage);

            if (entry.getAttempts() >= 3) {
                // Permanently failed – no more retries
                entry.setStatus(QueueStatus.failed);
                entry.setLockedUntil(null);
            } else {
                // Allow retry – backoff grows with each attempt (2 min, 4 min)
                entry.setStatus(QueueStatus.pending);
                entry.setLockedUntil(Instant.now().plusSeconds(120L * entry.getAttempts()));
            }

            emailQueueRepository.save(entry);
        });
    }

    /**
     * Updates the campaign_job sent/failed counters after a batch finishes.
     * Uses atomic increment queries to avoid race conditions if two workers
     * happen to finish a batch at the same time.
     * Also checks if the campaign is now fully complete.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void updateJobCounts(List<EmailQueue> batch, int sentCount, int failedCount) {
        if (batch.isEmpty()) return;

        // All emails in a batch belong to the same campaign
        Long campaignId = batch.get(0).getCampaign().getId();

        if (sentCount > 0) {
            campaignJobRepository.incrementSentCount(campaignId, sentCount);
        }
        if (failedCount > 0) {
            campaignJobRepository.incrementFailedCount(campaignId, failedCount);
        }

        // If no more pending emails exist, the job is done
        long remainingPending = emailQueueRepository
                .countByCampaignIdAndStatus(campaignId, QueueStatus.pending);

        if (remainingPending == 0) {
            Optional<CampaignJob> jobOpt = campaignJobRepository.findByCampaignId(campaignId);
            jobOpt.ifPresent(job -> {
                // Only mark complete if still processing – don't override paused/cancelled
                if (job.getStatus() == JobStatus.processing) {
                    job.setStatus(JobStatus.completed);
                    job.setCompletedAt(Instant.now());
                    campaignJobRepository.save(job);
                    log.info("Campaign {} sending complete.", campaignId);
                }
            });
        }
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // PRIVATE HELPERS
    // ─────────────────────────────────────────────────────────────────────────────

    /**
     * Checks if the campaign for a given queue entry has been paused.
     * Called before sending each email so pause takes effect mid-batch.
     */
    private boolean isCampaignPaused(EmailQueue queued) {
        if (queued.getCampaign() == null) return false;
        return campaignJobRepository
                .findByCampaignId(queued.getCampaign().getId())
                .map(job -> job.getStatus() == JobStatus.paused)
                .orElse(false);
    }
}