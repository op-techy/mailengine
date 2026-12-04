package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.SuppressionList;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface SuppressionListRepository extends JpaRepository<SuppressionList, Long> {
    boolean existsByEmail(String email);
    Optional<SuppressionList> findByEmail(String email);

    /** Inserts the (already normalised) address unless it is there; never fails on a concurrent insert. */
    @Modifying
    @Query(value = """
        INSERT INTO suppression_list (email, reason, created_at) VALUES (:email, :reason, NOW())
        ON CONFLICT (email) DO NOTHING
        """, nativeQuery = true)
    int insertIfAbsent(@Param("email") String email, @Param("reason") String reason);
}