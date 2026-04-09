package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.entity.enums.QueueStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface EmailQueueRepository extends JpaRepository<EmailQueue, Long> {

    // Finds pending emails eligible for sending – used by the original two-step approach
    @Query(value = """
        SELECT * FROM email_queue
        WHERE status = 'pending'
          AND (locked_until IS NULL OR locked_until < NOW())
        ORDER BY created_at
        LIMIT :limit
        FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    List<EmailQueue> findPendingEmailsForSending(@Param("limit") int limit);

    // Locks claimed emails by updating their status and lock expiry in one query
    @Modifying
    @Query("UPDATE EmailQueue e SET e.status = 'sending', e.lockedUntil = :lockedUntil WHERE e.id IN :ids")
    void lockEmailsForSending(@Param("ids") List<Long> ids, @Param("lockedUntil") Instant lockedUntil);

    // Updates the send result for a single email after a send attempt
    @Modifying
    @Query("UPDATE EmailQueue e SET e.status = :status, e.attempts = e.attempts + 1, e.errorMessage = :errorMessage, e.sentAt = :sentAt WHERE e.id = :id")
    void updateSendResult(@Param("id") Long id,
                          @Param("status") String status,
                          @Param("errorMessage") String errorMessage,
                          @Param("sentAt") Instant sentAt);

    // Combined claim query used by the worker – finds pending emails AND locks them
    // in a single round trip. FOR UPDATE SKIP LOCKED ensures two workers never
    // grab the same row simultaneously, like two cashiers serving different customers
    @Query(value = """
        SELECT * FROM email_queue
        WHERE status = 'pending'
          AND (locked_until IS NULL OR locked_until < NOW())
        ORDER BY created_at
        LIMIT :batchSize
        FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    List<EmailQueue> claimBatch(@Param("batchSize") int batchSize);

    // Counts remaining pending emails for a campaign – used by the worker to detect
    // when all emails have been processed and the job can be marked complete
    @Query("SELECT COUNT(e) FROM EmailQueue e WHERE e.campaign.id = :campaignId AND e.status = :status")
    long countByCampaignIdAndStatus(@Param("campaignId") Long campaignId,
                                    @Param("status") QueueStatus status);

    // Tracking lookups – used by TrackingService to identify which recipient
    // triggered an open, click, or unsubscribe event
    Optional<EmailQueue> findByPixelToken(String pixelToken);
    Optional<EmailQueue> findByClickToken(String clickToken);
    Optional<EmailQueue> findByUnsubToken(String unsubToken);

    // NEW: Lookup by SES message ID – used by the webhook to precisely match events
    Optional<EmailQueue> findByMessageId(String messageId);
}