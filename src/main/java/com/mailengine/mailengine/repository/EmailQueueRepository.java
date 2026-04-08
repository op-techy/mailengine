package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.EmailQueue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Repository
public interface EmailQueueRepository extends JpaRepository<EmailQueue, Long> {

    @Query(value = """
        SELECT * FROM email_queue
        WHERE status = 'pending'
          AND (locked_until IS NULL OR locked_until < NOW())
        ORDER BY created_at
        LIMIT :limit
        FOR UPDATE SKIP LOCKED
        """, nativeQuery = true)
    List<EmailQueue> findPendingEmailsForSending(@Param("limit") int limit);

    @Modifying
    @Query("UPDATE EmailQueue e SET e.status = 'sending', e.lockedUntil = :lockedUntil WHERE e.id IN :ids")
    void lockEmailsForSending(@Param("ids") List<Long> ids, @Param("lockedUntil") Instant lockedUntil);

    @Modifying
    @Query("UPDATE EmailQueue e SET e.status = :status, e.attempts = e.attempts + 1, e.errorMessage = :errorMessage, e.sentAt = :sentAt WHERE e.id = :id")
    void updateSendResult(@Param("id") Long id,
                          @Param("status") String status,
                          @Param("errorMessage") String errorMessage,
                          @Param("sentAt") Instant sentAt);

    // Tracking lookups (BE-4)
    Optional<EmailQueue> findByPixelToken(String pixelToken);
    Optional<EmailQueue> findByClickToken(String clickToken);
    Optional<EmailQueue> findByUnsubToken(String unsubToken);
}