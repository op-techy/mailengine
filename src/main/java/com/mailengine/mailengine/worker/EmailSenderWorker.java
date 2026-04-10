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
    private final EmailSender emailSender;   // CompositeEmailSender injected here

    @Value("${app.sending.batch-size:20}")
    private int batchSize;

    @Scheduled(fixedDelayString = "${app.sending.delay-ms:3000}")
    public void processEmailBatch() {
        List<EmailQueue> batch = claimBatch();
        if (batch.isEmpty()) return;

        log.info("Worker claimed {} emails", batch.size());
        int sentCount = 0;
        int failedCount = 0;

        for (EmailQueue queued : batch) {
            if (isCampaignPaused(queued)) {
                log.info("Campaign {} paused – skipping remaining", queued.getCampaign().getId());
                break;
            }

            String messageId = emailSender.send(
                    queued.getToEmail(),
                    queued.getFromName(),
                    queued.getFromEmail(),
                    queued.getSubjectLine(),
                    queued.getHtmlContent()
            );

            if (messageId != null) {
                markAsSent(queued.getId(), messageId);
                sentCount++;
            } else {
                markAsFailed(queued.getId(), "Email sender rejected the message");
                failedCount++;
            }
        }

        if (sentCount > 0 || failedCount > 0) {
            updateJobCounts(batch, sentCount, failedCount);
        }
        log.info("Worker batch complete – sent: {}, failed: {}", sentCount, failedCount);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public List<EmailQueue> claimBatch() {
        List<EmailQueue> batch = emailQueueRepository.claimBatch(batchSize);
        for (EmailQueue entry : batch) {
            entry.setStatus(QueueStatus.sending);
            entry.setLockedUntil(Instant.now().plusSeconds(600));
        }
        emailQueueRepository.saveAll(batch);
        return batch;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAsSent(Long queueId, String messageId) {
        emailQueueRepository.findById(queueId).ifPresent(entry -> {
            entry.setStatus(QueueStatus.sent);
            entry.setSentAt(Instant.now());
            entry.setMessageId(messageId);
            emailQueueRepository.save(entry);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void markAsFailed(Long queueId, String errorMessage) {
        emailQueueRepository.findById(queueId).ifPresent(entry -> {
            entry.setAttempts(entry.getAttempts() + 1);
            entry.setErrorMessage(errorMessage);
            if (entry.getAttempts() >= 3) {
                entry.setStatus(QueueStatus.failed);
                entry.setLockedUntil(null);
            } else {
                entry.setStatus(QueueStatus.pending);
                entry.setLockedUntil(Instant.now().plusSeconds(120L * entry.getAttempts()));
            }
            emailQueueRepository.save(entry);
        });
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void updateJobCounts(List<EmailQueue> batch, int sentCount, int failedCount) {
        if (batch.isEmpty()) return;
        Long campaignId = batch.get(0).getCampaign().getId();

        if (sentCount > 0) campaignJobRepository.incrementSentCount(campaignId, sentCount);
        if (failedCount > 0) campaignJobRepository.incrementFailedCount(campaignId, failedCount);

        long remainingPending = emailQueueRepository
                .countByCampaignIdAndStatus(campaignId, QueueStatus.pending);
        if (remainingPending == 0) {
            Optional<CampaignJob> jobOpt = campaignJobRepository.findByCampaignId(campaignId);
            jobOpt.ifPresent(job -> {
                if (job.getStatus() == JobStatus.processing) {
                    job.setStatus(JobStatus.completed);
                    job.setCompletedAt(Instant.now());
                    campaignJobRepository.save(job);
                    log.info("Campaign {} sending complete.", campaignId);
                }
            });
        }
    }

    private boolean isCampaignPaused(EmailQueue queued) {
        if (queued.getCampaign() == null) return false;
        return campaignJobRepository
                .findByCampaignId(queued.getCampaign().getId())
                .map(job -> job.getStatus() == JobStatus.paused)
                .orElse(false);
    }
}