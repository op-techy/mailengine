package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.Recipient;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface RecipientRepository extends JpaRepository<Recipient, Long> {
    Page<Recipient> findByAccountId(Long accountId, Pageable pageable);
    Optional<Recipient> findByAccountIdAndEmail(Long accountId, String email);
    boolean existsByAccountIdAndEmail(Long accountId, String email);

    // Added by Ahmed for SES webhook
    Optional<Recipient> findByEmail(String email);

    // Added by Ope for recipient list membership
    @Query("SELECT r FROM Recipient r JOIN RecipientListMember rlm ON r.id = rlm.recipient.id WHERE rlm.recipientList.id = :listId")
    Page<Recipient> findByRecipientListId(@Param("listId") Long listId, Pageable pageable);

    @Query("SELECT r FROM Recipient r JOIN RecipientListMember rlm ON r.id = rlm.recipient.id WHERE rlm.recipientList.id = :listId AND (LOWER(r.email) LIKE LOWER(CONCAT('%', :search, '%')) OR LOWER(r.firstName) LIKE LOWER(CONCAT('%', :search, '%')) OR LOWER(r.lastName) LIKE LOWER(CONCAT('%', :search, '%')))")
    Page<Recipient> searchByRecipientListId(@Param("listId") Long listId, @Param("search") String search, Pageable pageable);
}