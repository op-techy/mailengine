package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.Campaign;
import com.mailengine.mailengine.entity.enums.CampaignStatus;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface CampaignRepository extends JpaRepository<Campaign, Long> {

    // Fetch all campaigns for an account (used on the campaigns list page)
    Page<Campaign> findByAccountId(Long accountId, Pageable pageable);

    // Fetch campaigns filtered by status (e.g. ?status=sent)
    Page<Campaign> findByAccountIdAndStatus(Long accountId, CampaignStatus status, Pageable pageable);

    /**
     * Finds the most recent campaign that was sent to a given recipient.
     * This is used by the SES webhook when a bounce/complaint/delivery occurs
     * and we only know the recipient email, not the exact campaign.
     */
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