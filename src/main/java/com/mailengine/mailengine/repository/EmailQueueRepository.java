package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.entity.enums.QueueStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface EmailQueueRepository extends JpaRepository<EmailQueue, Long> {

    // The core SKIP LOCKED query — used by the sending worker to claim
    // a batch of pending emails without overlapping with other workers.
    // Think of it like two cashiers each grabbing different customers from the queue.
    @Query(value = """
        SELECT * FROM email_queue
        WHERE status = 'pending'
        AND (locked_until IS NULL OR locked_until < NOW())
        ORDER BY created_at
        LIMIT :batchSize
        FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    List<EmailQueue> claimBatch(@Param("batchSize") int batchSize);

    // Look up a queued email by its pixel token — used by the open tracking endpoint
    Optional<EmailQueue> findByPixelToken(String pixelToken);

    // Look up a queued email by its click token — used by the click tracking endpoint
    Optional<EmailQueue> findByClickToken(String clickToken);

    // Look up a queued email by its unsubscribe token — used by the unsubscribe endpoint
    Optional<EmailQueue> findByUnsubToken(String unsubToken);

    // Count how many emails are still pending for a campaign
    long countByCampaignIdAndStatus(Long campaignId, QueueStatus status);
}