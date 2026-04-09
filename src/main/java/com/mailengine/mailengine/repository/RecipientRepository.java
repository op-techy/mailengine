package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.Recipient;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface RecipientRepository extends JpaRepository<Recipient, Long> {
    Page<Recipient> findByAccountId(Long accountId, Pageable pageable);
    Optional<Recipient> findByAccountIdAndEmail(Long accountId, String email);
    boolean existsByAccountIdAndEmail(Long accountId, String email);

    // Added by Ahmed for SES webhook
    Optional<Recipient> findByEmail(String email);
}