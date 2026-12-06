package com.mailengine.mailengine.worker;

import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.entity.enums.CampaignStatus;
import com.mailengine.mailengine.entity.enums.JobStatus;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.entity.enums.QueueStatus;
import com.mailengine.mailengine.repository.CampaignJobRepository;
import com.mailengine.mailengine.repository.CampaignRepository;
import com.mailengine.mailengine.repository.EmailQueueRepository;
import com.mailengine.mailengine.repository.RecipientRepository;
import com.mailengine.mailengine.service.SuppressionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * The database steps of sending, each in its own short transaction.
 *
 * <p>These used to be methods of {@link EmailSenderWorker} itself. Spring applies {@code @Transactional} through
 * a proxy, and a call from one method of a bean to another of the same bean skips the proxy, so none of them
 * actually ran in a transaction. As a separate bean, every call goes through the proxy.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EmailQueueStore {

    /** How long a claim lasts. A worker that dies mid-batch loses its emails to another worker after this. */
    static final Duration CLAIM = Duration.ofMinutes(10);
    static final int MAX_ATTEMPTS = 3;
    /** Retry delay grows with each attempt: 2 min, then 4 min. */
    static final Duration RETRY_STEP = Duration.ofMinutes(2);

    private final EmailQueueRepository emailQueueRepository;
    private final CampaignJobRepository campaignJobRepository;
    private final CampaignRepository campaignRepository;
    private final RecipientRepository recipientRepository;
    private final SuppressionService suppressionService;

    /**
     * Claims up to {@code batchSize} emails with {@code SELECT ... FOR UPDATE SKIP LOCKED}: the row locks are held
     * until this transaction commits, so two workers never claim the same email.
     */
    @Transactional
    public List<EmailQueue> claimBatch(int batchSize) {
        List<EmailQueue> batch = emailQueueRepository.claimBatch(batchSize, LocalDateTime.now(ZoneOffset.UTC));
        Instant claimEnds = Instant.now().plus(CLAIM);
        for (EmailQueue entry : batch) {
            entry.setStatus(QueueStatus.sending);
            entry.setLockedUntil(claimEnds);
        }
        return emailQueueRepository.saveAll(batch);
    }

    @Transactional(readOnly = true)
    public boolean isPaused(Long campaignId) {
        return campaignJobRepository.findByCampaignId(campaignId)
                .map(job -> job.getStatus() == JobStatus.paused)
                .orElse(false);
    }

    /**
     * Whether the email may still go out. Eligibility was checked when the campaign was queued, but a long send
     * can run for hours: anyone who unsubscribed, bounced or complained since then must not get it. The claimed
     * entity is detached, so the recipient's status is read again.
     */
    @Transactional(readOnly = true)
    public boolean stillEligible(EmailQueue queued) {
        if (suppressionService.isSuppressed(queued.getToEmail())) return false;
        if (queued.getRecipient() == null) return true;
        return recipientRepository.findById(queued.getRecipient().getId())
                .map(r -> r.getStatus() == RecipientStatus.active)
                .orElse(false);
    }

    /** Drops a claimed email without sending it (its recipient opted out); it is not an attempt. */
    @Transactional
    public void markSkipped(Long queueId, String reason) {
        emailQueueRepository.findById(queueId).ifPresent(entry -> {
            entry.setStatus(QueueStatus.skipped);
            entry.setErrorMessage(reason);
            entry.setLockedUntil(null);
        });
    }

    /** Records a sent email. Its message ID matches later SES bounce, complaint and delivery webhooks to it. */
    @Transactional
    public void markSent(Long queueId, String messageId) {
        emailQueueRepository.findById(queueId).ifPresent(entry -> {
            entry.setStatus(QueueStatus.sent);
            entry.setSentAt(Instant.now());
            entry.setMessageId(messageId);
            entry.setLockedUntil(null);
        });
    }

    /**
     * Records a failed attempt. Before the last attempt the email goes back to 'pending' with a growing delay.
     *
     * @return {@code true} if the email has now failed for good (only those count as failed)
     */
    @Transactional
    public boolean markFailed(Long queueId, String errorMessage) {
        EmailQueue entry = emailQueueRepository.findById(queueId).orElse(null);
        if (entry == null) return false;
        int attempts = (entry.getAttempts() == null ? 0 : entry.getAttempts()) + 1;
        entry.setAttempts(attempts);
        entry.setErrorMessage(errorMessage);
        if (attempts >= MAX_ATTEMPTS) {
            entry.setStatus(QueueStatus.failed);
            entry.setLockedUntil(null);
            return true;
        }
        entry.setStatus(QueueStatus.pending);
        entry.setLockedUntil(Instant.now().plus(RETRY_STEP.multipliedBy(attempts)));
        return false;
    }

    /** Hands a claimed but unsent email back (its campaign was paused); it is not an attempt. */
    @Transactional
    public void release(Long queueId) {
        emailQueueRepository.findById(queueId).ifPresent(entry -> {
            entry.setStatus(QueueStatus.pending);
            entry.setLockedUntil(null);
        });
    }

    /**
     * Adds one batch's results to the campaign's job and campaign counters (atomic SQL increments, safe with
     * several workers), then finishes the campaign if none of its emails is waiting or in flight any more.
     */
    @Transactional
    public void recordProgress(Long campaignId, int sent, int failed, int skipped) {
        if (sent > 0) {
            campaignJobRepository.incrementSentCount(campaignId, sent);
            campaignRepository.incrementTotalSent(campaignId, sent);
        }
        if (failed > 0) campaignJobRepository.incrementFailedCount(campaignId, failed);
        if (skipped > 0) campaignJobRepository.incrementSkippedCount(campaignId, skipped);
        finishIfDone(campaignId);
    }

    /**
     * Completes the campaign's job, and marks the campaign sent (or failed, if nothing went out), once none of its
     * emails is waiting or in flight.
     *
     * <p>A paused job is completed too. A pause can land while the batch's last email is being sent: that email
     * still goes out, and nothing is left to resume. Leaving the job paused would keep the campaign in
     * {@code sending} for good, because the worker only finishes a campaign after sending one of its emails.
     */
    @Transactional
    public void finishIfDone(Long campaignId) {
        long open = emailQueueRepository.countByCampaignIdAndStatusIn(
                campaignId, List.of(QueueStatus.pending, QueueStatus.sending));
        if (open > 0) return;

        campaignJobRepository.findByCampaignId(campaignId).ifPresent(job -> {
            if (job.getStatus() == JobStatus.completed) return;
            job.setStatus(JobStatus.completed);
            job.setCompletedAt(Instant.now());
            boolean anySent = job.getSentCount() != null && job.getSentCount() > 0;
            campaignRepository.updateStatusIf(campaignId, CampaignStatus.sending,
                    anySent ? CampaignStatus.sent : CampaignStatus.failed);
            log.info("Campaign {} finished: sent {}, failed {}", campaignId, job.getSentCount(), job.getFailedCount());
        });
    }
}
