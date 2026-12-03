package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.Campaign;
import com.mailengine.mailengine.entity.enums.CampaignStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface CampaignRepository extends JpaRepository<Campaign, Long> {

    /** How many campaigns use the template (a template in use can't be deleted). */
    long countByTemplateId(Long templateId);

    Page<Campaign> findByStatus(CampaignStatus status, Pageable pageable);

    /** Scheduled campaigns whose send time has arrived. */
    List<Campaign> findByStatusAndScheduledAtLessThanEqual(CampaignStatus status, Instant time);

    @Modifying
    @Query("update Campaign c set c.totalSent = coalesce(c.totalSent, 0) + :count where c.id = :id")
    int incrementTotalSent(@Param("id") Long id, @Param("count") int count);

    /** Changes the status only if it is still {@code from}; returns 1 if it changed, 0 if not. */
    @Modifying
    @Query("update Campaign c set c.status = :to where c.id = :id and c.status = :from")
    int updateStatusIf(@Param("id") Long id, @Param("from") CampaignStatus from, @Param("to") CampaignStatus to);

    @Query("""
           SELECT c
           FROM Campaign c
           JOIN EmailQueue eq ON eq.campaign.id = c.id
           WHERE eq.recipient.id = :recipientId
           ORDER BY c.createdAt DESC
           LIMIT 1
           """)
    Optional<Campaign> findFirstByRecipientIdOrderByCreatedAtDesc(@Param("recipientId") Long recipientId);
}