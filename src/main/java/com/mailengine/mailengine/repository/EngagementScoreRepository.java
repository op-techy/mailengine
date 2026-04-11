package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.EngagementScore;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;

@Repository
public interface EngagementScoreRepository extends JpaRepository<EngagementScore, Long> {

    /**
     * Updates the raw activity counts for all recipients based on the last 90 days of tracking events.
     * This is the foundation for the nightly scoring job.
     */
    @Modifying
    @Query(value = """
            INSERT INTO engagement_scores (recipient_id, account_id, campaigns_sent, campaigns_opened, campaigns_clicked, last_open_at, last_click_at, updated_at)
            SELECT
                r.id AS recipient_id,
                r.account_id,
                COALESCE(sent_counts.sent, 0) AS campaigns_sent,
                COALESCE(open_counts.opened, 0) AS campaigns_opened,
                COALESCE(click_counts.clicked, 0) AS campaigns_clicked,
                open_events.last_open_at,
                click_events.last_click_at,
                NOW() AS updated_at
            FROM recipients r
            LEFT JOIN (
                SELECT eq.recipient_id, COUNT(DISTINCT eq.campaign_id) AS sent
                FROM email_queue eq
                WHERE eq.created_at > NOW() - INTERVAL '90 days'
                GROUP BY eq.recipient_id
            ) sent_counts ON sent_counts.recipient_id = r.id
            LEFT JOIN (
                SELECT te.recipient_id, COUNT(DISTINCT te.campaign_id) AS opened
                FROM tracking_events te
                WHERE te.event_type = 'open'
                  AND te.created_at > NOW() - INTERVAL '90 days'
                GROUP BY te.recipient_id
            ) open_counts ON open_counts.recipient_id = r.id
            LEFT JOIN (
                SELECT te.recipient_id, COUNT(DISTINCT te.campaign_id) AS clicked
                FROM tracking_events te
                WHERE te.event_type = 'click'
                  AND te.created_at > NOW() - INTERVAL '90 days'
                GROUP BY te.recipient_id
            ) click_counts ON click_counts.recipient_id = r.id
            LEFT JOIN (
                SELECT recipient_id, MAX(created_at) AS last_open_at
                FROM tracking_events
                WHERE event_type = 'open'
                GROUP BY recipient_id
            ) open_events ON open_events.recipient_id = r.id
            LEFT JOIN (
                SELECT recipient_id, MAX(created_at) AS last_click_at
                FROM tracking_events
                WHERE event_type = 'click'
                GROUP BY recipient_id
            ) click_events ON click_events.recipient_id = r.id
            WHERE r.status = 'active'
            ON CONFLICT (recipient_id) DO UPDATE SET
                account_id = EXCLUDED.account_id,
                campaigns_sent = EXCLUDED.campaigns_sent,
                campaigns_opened = EXCLUDED.campaigns_opened,
                campaigns_clicked = EXCLUDED.campaigns_clicked,
                last_open_at = EXCLUDED.last_open_at,
                last_click_at = EXCLUDED.last_click_at,
                updated_at = NOW()
            """, nativeQuery = true)
    void refreshEngagementCounts();

    /**
     * Finds all engagement scores for a given account.
     */
    List<EngagementScore> findByAccountId(Long accountId);
}