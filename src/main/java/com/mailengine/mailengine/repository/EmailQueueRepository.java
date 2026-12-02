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

    // Timestamps are TIMESTAMP (no time zone) columns that Hibernate fills in UTC, while the database's NOW()
    // is in the connection's time zone (the JVM's). Comparing against NOW() was off by the server's UTC offset
    // (claims and retry delays expired early on any non-UTC server), so "now" is passed in, in UTC.
    //
    // Combined claim query used by the worker – finds pending emails AND locks them
    // in a single round trip. FOR UPDATE SKIP LOCKED ensures two workers never
    // grab the same row simultaneously, like two cashiers serving different customers
    //
    // Also takes back emails left in 'sending' whose claim has expired (the worker that claimed them died
    // before recording a result), and never takes emails of a paused campaign, so a paused campaign can't
    // fill every batch and starve the others.
    @Query(value = """
        SELECT e.* FROM email_queue e
        WHERE ((e.status = 'pending' AND (e.locked_until IS NULL OR e.locked_until < :nowUtc))
            OR (e.status = 'sending' AND e.locked_until < :nowUtc))
          AND NOT EXISTS (SELECT 1 FROM campaign_jobs j
                          WHERE j.campaign_id = e.campaign_id AND j.status = 'paused')
        ORDER BY e.created_at, e.id
        LIMIT :batchSize
        FOR UPDATE OF e SKIP LOCKED
        """, nativeQuery = true)
    List<EmailQueue> claimBatch(@Param("batchSize") int batchSize, @Param("nowUtc") java.time.LocalDateTime nowUtc);

    /** Emails of a campaign still waiting or in flight; zero means the campaign has finished. */
    long countByCampaignIdAndStatusIn(Long campaignId, java.util.Collection<QueueStatus> statuses);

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