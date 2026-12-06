package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.*;
import com.mailengine.mailengine.dto.response.AuthResponse;
import com.mailengine.mailengine.entity.EmailVerificationToken;
import com.mailengine.mailengine.entity.PasswordResetToken;
import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.UnauthorizedException;
import com.mailengine.mailengine.repository.EmailVerificationTokenRepository;
import com.mailengine.mailengine.repository.PasswordResetTokenRepository;
import com.mailengine.mailengine.repository.UserRepository;
import com.mailengine.mailengine.security.JwtService;
import com.mailengine.mailengine.security.RateLimiter;
import com.mailengine.mailengine.security.SecurityUtils;
import com.mailengine.mailengine.security.TokenHashing;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
@Slf4j
public class AuthService {

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final int LOCKOUT_MINUTES = 15;

    private final UserRepository userRepository;
    private final EmailVerificationTokenRepository verificationTokenRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;

    /** At most 3 password reset emails per address per hour, however many clients ask (see AuthRateLimitFilter). */
    private final RateLimiter resetEmailsPerAddress = new RateLimiter(3, Duration.ofHours(1));

    public void register(RegisterRequest request) {
        throw new BadRequestException("Self-registration is disabled. Contact your administrator.");
    }

    public void verifyEmail(String token) {
        EmailVerificationToken evt = verificationTokenRepository.findByToken(TokenHashing.sha256Hex(token))
                .orElseThrow(() -> new BadRequestException("Invalid or expired verification link"));

        if (evt.isUsed() || evt.isExpired()) {
            throw new BadRequestException("Verification link has expired or already been used");
        }

        User user = evt.getUser();
        if (Boolean.TRUE.equals(user.getEmailVerified())) {
            evt.setUsed(true);
            verificationTokenRepository.save(evt);
            return;
        }

        user.setEmailVerified(true);
        userRepository.save(user);
        evt.setUsed(true);
        verificationTokenRepository.save(evt);
    }

    /**
     * Logs a user in and returns their token.
     *
     * <p>A wrong password records the failed attempt and then throws, so that save must not roll back, or the
     * lockout would never trigger. A lock that has run out gives a fresh set of attempts; otherwise one typo after
     * the lockout would lock the account again at once.
     *
     * <p>An unverified email address and an expired temporary password are checked only after the password
     * matches, so they can't be used to probe which addresses have accounts. Neither counts as a failed attempt:
     * the password was right.
     */
    @Transactional(noRollbackFor = UnauthorizedException.class)
    public AuthResponse login(LoginRequest request) {
        User user = userRepository.findByEmailIgnoreCase(normalizeEmail(request.getEmail()))
                .orElseThrow(() -> new UnauthorizedException("Invalid email or password"));

        if (user.isLocked()) {
            throw new UnauthorizedException("Account locked, try again later");
        }

        if (user.getLockedUntil() != null) {
            user.setLockedUntil(null);
            user.setFailedLoginAttempts(0);
        }

        if (!passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            int attempts = (user.getFailedLoginAttempts() == null ? 0 : user.getFailedLoginAttempts()) + 1;
            user.setFailedLoginAttempts(attempts);
            if (attempts >= MAX_FAILED_ATTEMPTS) {
                user.setLockedUntil(Instant.now().plus(LOCKOUT_MINUTES, ChronoUnit.MINUTES));
            }
            userRepository.save(user);
            throw new UnauthorizedException("Invalid email or password");
        }

        if (!Boolean.TRUE.equals(user.getEmailVerified())) {
            throw new UnauthorizedException("Please verify your email before logging in");
        }

        if (user.isTemporaryPasswordExpired()) {
            throw new UnauthorizedException("Temporary password has expired. Ask an administrator for a new one.");
        }

        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setLastLogin(Instant.now());
        userRepository.save(user);

        String token = jwtService.generateToken(user);
        boolean mustChange = Boolean.TRUE.equals(user.getMustChangePwd());

        return new AuthResponse(
                token,
                new AuthResponse.UserDto(user.getId(), user.getName(), user.getEmail(), user.getRole()),
                jwtService.getExpirationTime(),
                mustChange
        );
    }

    /**
     * Changes the password and signs the user out everywhere, then returns a fresh token for this session,
     * so whoever made the change stays logged in.
     */
    public AuthResponse changePassword(ChangePasswordRequest request) {
        User user = SecurityUtils.currentUser();
        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPasswordHash())) {
            throw new BadRequestException("Current password is incorrect");
        }
        if (passwordEncoder.matches(request.getNewPassword(), user.getPasswordHash())) {
            throw new BadRequestException("New password must be different from the current password");
        }
        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        user.setMustChangePwd(false);
        user.setTempPasswordExpiresAt(null);
        user.revokeTokens();
        userRepository.save(user);

        return new AuthResponse(
                jwtService.generateToken(user),
                new AuthResponse.UserDto(user.getId(), user.getName(), user.getEmail(), user.getRole()),
                jwtService.getExpirationTime(),
                false
        );
    }

    /**
     * Emails a password reset link valid for an hour, if the address has an account and isn't rate limited. The
     * caller's answer is the same either way, so it doesn't reveal whether the address has an account. Only the
     * token's hash is stored; the token itself exists only in the email.
     */
    public void forgotPassword(ForgotPasswordRequest request) {
        userRepository.findByEmailIgnoreCase(normalizeEmail(request.getEmail())).ifPresent(user -> {
            if (resetEmailsPerAddress.tryAcquire(user.getEmail()) > 0) {
                log.warn("Password reset emails to user {} are rate limited", user.getId());
                return;
            }
            passwordResetTokenRepository.deleteByUserId(user.getId());
            String token = UUID.randomUUID().toString();
            passwordResetTokenRepository.save(new PasswordResetToken(
                    TokenHashing.sha256Hex(token), user, Instant.now().plus(1, ChronoUnit.HOURS)));
            emailService.sendPasswordResetEmail(user.getEmail(), token);
        });
    }

    /**
     * Sets a new password from a reset link and ends every session, since a reset is often because of a suspected
     * compromise.
     */
    public void resetPassword(ResetPasswordRequest request) {
        PasswordResetToken prt = passwordResetTokenRepository.findByToken(TokenHashing.sha256Hex(request.getToken()))
                .orElseThrow(() -> new BadRequestException("Invalid or expired reset link"));
        if (prt.isUsed() || prt.isExpired()) {
            throw new BadRequestException("Reset link has expired or already been used");
        }
        User user = prt.getUser();
        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        user.setMustChangePwd(false);
        user.setTempPasswordExpiresAt(null);
        user.revokeTokens();
        userRepository.save(user);
        prt.setUsed(true);
        passwordResetTokenRepository.save(prt);
    }

    private static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }
}