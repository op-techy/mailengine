package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);
    boolean existsByEmail(String email);

    /** Emails are matched case-insensitively: Admin@x.com and admin@x.com are the same account. */
    Optional<User> findByEmailIgnoreCase(String email);
    boolean existsByEmailIgnoreCase(String email);

    /** Detaches users invited by {@code inviterId} so the inviter can be deleted (FK users.invited_by). */
    @Modifying
    @Query("update User u set u.invitedBy = null where u.invitedBy.id = :inviterId")
    int clearInvitedBy(@Param("inviterId") Long inviterId);
}
