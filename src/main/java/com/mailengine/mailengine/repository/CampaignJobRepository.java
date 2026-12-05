package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.CampaignJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/**
 * Campaign jobs. The counters are incremented with a single UPDATE each, so concurrent sends can't lose counts.
 * Those updates are {@code @Transactional} because a {@code @Modifying} query only runs inside a transaction.
 */
@Repository
public interface CampaignJobRepository extends JpaRepository<CampaignJob, Long> {

    Optional<CampaignJob> findByCampaignId(Long campaignId);

    @Transactional
    @Modifying
    @Query("""
        UPDATE CampaignJob j
        SET j.sentCount = j.sentCount + :count
        WHERE j.campaign.id = :campaignId
    """)
    void incrementSentCount(@Param("campaignId") Long campaignId, @Param("count") int count);

    @Transactional
    @Modifying
    @Query("""
        UPDATE CampaignJob j
        SET j.failedCount = j.failedCount + :count
        WHERE j.campaign.id = :campaignId
    """)
    void incrementFailedCount(@Param("campaignId") Long campaignId, @Param("count") int count);

    /** Emails not sent because the recipient opted out after they were queued. */
    @Transactional
    @Modifying
    @Query("""
        UPDATE CampaignJob j
        SET j.skippedCount = COALESCE(j.skippedCount, 0) + :count
        WHERE j.campaign.id = :campaignId
    """)
    void incrementSkippedCount(@Param("campaignId") Long campaignId, @Param("count") int count);
}
