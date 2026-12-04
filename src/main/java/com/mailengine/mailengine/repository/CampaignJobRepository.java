package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.CampaignJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

@Repository
public interface CampaignJobRepository extends JpaRepository<CampaignJob, Long> {

    // Fetch the job for a specific campaign
    Optional<CampaignJob> findByCampaignId(Long campaignId);

    // Atomically increments sentCount after each successful batch.
    // @Transactional is required here because @Modifying queries are
    // update/delete operations — the database refuses to run them without
    // an active transaction. Think of it like needing a signed receipt
    // before the warehouse will let you update the inventory count.
    @Transactional
    @Modifying
    @Query("""
        UPDATE CampaignJob j
        SET j.sentCount = j.sentCount + :count
        WHERE j.campaign.id = :campaignId
    """)
    void incrementSentCount(@Param("campaignId") Long campaignId, @Param("count") int count);

    // Same reasoning as above — atomically increments failedCount
    @Transactional
    @Modifying
    @Query("""
        UPDATE CampaignJob j
        SET j.failedCount = j.failedCount + :count
        WHERE j.campaign.id = :campaignId
    """)
    void incrementFailedCount(@Param("campaignId") Long campaignId, @Param("count") int count);

    // Atomically increments skippedCount: emails not sent because the recipient opted out after queueing
    @Transactional
    @Modifying
    @Query("""
        UPDATE CampaignJob j
        SET j.skippedCount = COALESCE(j.skippedCount, 0) + :count
        WHERE j.campaign.id = :campaignId
    """)
    void incrementSkippedCount(@Param("campaignId") Long campaignId, @Param("count") int count);
}
