package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.CampaignJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface CampaignJobRepository extends JpaRepository<CampaignJob, Long> {

    // Fetch the job for a specific campaign
    Optional<CampaignJob> findByCampaignId(Long campaignId);

    // Increment sentCount after each successful batch — done in one query
    // to avoid race conditions between concurrent workers
    @Modifying
    @Query("""
        UPDATE CampaignJob j
        SET j.sentCount = j.sentCount + :count
        WHERE j.campaign.id = :campaignId
    """)
    void incrementSentCount(@Param("campaignId") Long campaignId, @Param("count") int count);

    // Increment failedCount after each failed send attempt
    @Modifying
    @Query("UPDATE CampaignJob j " +
            "SET j.failedCount = j.failedCount + :count " +
            "WHERE j.campaign.id = :campaignId")
    void incrementFailedCount(@Param("campaignId") Long campaignId, @Param("count") int count);
}