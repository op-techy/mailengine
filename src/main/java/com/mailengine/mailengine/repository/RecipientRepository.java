package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.Recipient;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface RecipientRepository extends JpaRepository<Recipient, Long> {
    Page<Recipient> findByAccountId(Long accountId, Pageable pageable);
    Optional<Recipient> findByAccountIdAndEmail(Long accountId, String email);
    boolean existsByAccountIdAndEmail(Long accountId, String email);

    // For SES webhook – find by email alone (used when account context is unavailable)
    Optional<Recipient> findByEmail(String email);
}