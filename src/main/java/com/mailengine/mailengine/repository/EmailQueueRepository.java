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

    @Modifying
    @Query("UPDATE EmailQueue e SET e.status = 'sending', e.lockedUntil = :lockedUntil WHERE e.id IN :ids")
    void lockEmailsForSending(@Param("ids") List<Long> ids, @Param("lockedUntil") Instant lockedUntil);

    @Modifying
    @Query("UPDATE EmailQueue e SET e.status = :status, e.attempts = e.attempts + 1, e.errorMessage = :errorMessage, e.sentAt = :sentAt WHERE e.id = :id")
    void updateSendResult(@Param("id") Long id,
                          @Param("status") String status,
                          @Param("errorMessage") String errorMessage,
                          @Param("sentAt") Instant sentAt);

    /**
     * Finds the next emails to send and locks them, in one round trip. {@code FOR UPDATE SKIP LOCKED} means two
     * workers never take the same row.
     *
     * <p>Also takes back emails left in 'sending' whose claim has expired (the worker that claimed them died
     * before recording a result), and never takes emails of a paused campaign, so a paused campaign can't fill
     * every batch and starve the others.
     *
     * <p>Timestamps are TIMESTAMP (no time zone) columns that Hibernate fills in UTC, while the database's NOW()
     * is in the connection's time zone (the JVM's). Comparing against NOW() was off by the server's UTC offset
     * (claims and retry delays expired early on any non-UTC server), so "now" is passed in, in UTC.
     */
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

    @Query("SELECT COUNT(e) FROM EmailQueue e WHERE e.campaign.id = :campaignId AND e.status = :status")
    long countByCampaignIdAndStatus(@Param("campaignId") Long campaignId,
                                    @Param("status") QueueStatus status);

    /** The email whose open, click or unsubscribe link was hit, by its tracking token. */
    Optional<EmailQueue> findByPixelToken(String pixelToken);
    Optional<EmailQueue> findByClickToken(String clickToken);
    Optional<EmailQueue> findByUnsubToken(String unsubToken);

    /** The email an SES webhook event is about. */
    Optional<EmailQueue> findByMessageId(String messageId);
}