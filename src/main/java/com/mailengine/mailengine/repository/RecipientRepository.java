package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.Recipient;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface RecipientRepository extends JpaRepository<Recipient, Long> {

    Optional<Recipient> findByEmail(String email);
    boolean existsByEmail(String email);

    @Query("SELECT r FROM Recipient r JOIN RecipientListMember rlm ON r.id = rlm.recipient.id WHERE rlm.recipientList.id = :listId")
    Page<Recipient> findByRecipientListId(@Param("listId") Long listId, Pageable pageable);

    @Query("SELECT r FROM Recipient r JOIN RecipientListMember rlm ON r.id = rlm.recipient.id WHERE rlm.recipientList.id = :listId AND (LOWER(r.email) LIKE LOWER(CONCAT('%', :search, '%')) OR LOWER(r.firstName) LIKE LOWER(CONCAT('%', :search, '%')) OR LOWER(r.lastName) LIKE LOWER(CONCAT('%', :search, '%')))")
    Page<Recipient> searchByRecipientListId(@Param("listId") Long listId, @Param("search") String search, Pageable pageable);

    /**
     * Everyone a campaign may be sent to, in one query: active recipients in any of the campaign's lists whose
     * address isn't on the suppression list. An address in several lists (or spelt with different case) appears
     * once, as its lowest-id recipient. Ordered by id so the queue is built in a stable order.
     */
    @Query(value = """
            SELECT r.* FROM recipients r
            WHERE r.id IN (
                SELECT DISTINCT ON (lower(trim(r2.email))) r2.id
                FROM recipients r2
                JOIN recipient_list_members m ON m.recipient_id = r2.id
                JOIN campaign_recipient_lists c ON c.recipient_list_id = m.recipient_list_id
                WHERE c.campaign_id = :campaignId
                  AND r2.status = 'active'
                  AND NOT EXISTS (SELECT 1 FROM suppression_list s WHERE s.email = lower(trim(r2.email)))
                ORDER BY lower(trim(r2.email)), r2.id
            )
            ORDER BY r.id
            """, nativeQuery = true)
    List<Recipient> findEligibleForCampaign(@Param("campaignId") Long campaignId);
}
