package com.mailengine.mailengine.entity;
import com.mailengine.mailengine.entity.enums.Role;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

@Getter @Setter
@Entity
@EntityListeners(AuditingEntityListener.class)
@Table(name = "users")
public class User implements UserDetails {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Size(max = 255) @NotNull
    @Column(name = "name", nullable = false)
    private String name;

    @Size(max = 255) @NotNull
    @Column(name = "email", nullable = false, unique = true)
    private String email;

    @Size(max = 255) @NotNull
    @Column(name = "password_hash", nullable = false)
    private String passwordHash;

    @NotNull
    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private Role role;

    @ColumnDefault("false")
    @Column(name = "email_verified")
    private Boolean emailVerified = false;

    @ColumnDefault("false")
    @Column(name = "must_change_pwd")
    private Boolean mustChangePwd = false;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "invited_by")
    private User invitedBy;

    @Column(name = "last_login")
    private Instant lastLogin;

    @ColumnDefault("0")
    @Column(name = "failed_login_attempts", nullable = false)
    private Integer failedLoginAttempts = 0;

    @Column(name = "locked_until")
    private Instant lockedUntil;

    /** Raised on every password change; tokens issued with an older version are refused (see JwtAuthFilter). */
    @ColumnDefault("0")
    @Column(name = "token_version", nullable = false)
    private Integer tokenVersion = 0;

    /** When the current temporary password stops working; null when the password isn't temporary or never expires. */
    @Column(name = "temp_password_expires_at")
    private Instant tempPasswordExpiresAt;

    /** True when the user is still on a temporary password whose time is up. */
    public boolean isTemporaryPasswordExpired() {
        return Boolean.TRUE.equals(mustChangePwd)
                && tempPasswordExpiresAt != null
                && !Instant.now().isBefore(tempPasswordExpiresAt);
    }

    /** Signs the user out everywhere: every token issued so far stops working. */
    public void revokeTokens() {
        tokenVersion = (tokenVersion == null ? 0 : tokenVersion) + 1;
    }

    @CreatedDate
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return List.of(new SimpleGrantedAuthority("ROLE_" + role.name()));
    }
    @Override public String getPassword() { return passwordHash; }
    @Override public String getUsername() { return email; }

    public boolean isLocked() {
        return lockedUntil != null && Instant.now().isBefore(lockedUntil);
    }
}