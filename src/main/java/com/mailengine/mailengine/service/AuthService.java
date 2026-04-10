package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.*;
import com.mailengine.mailengine.dto.response.AuthResponse;
import com.mailengine.mailengine.entity.Account;
import com.mailengine.mailengine.entity.EmailVerificationToken;
import com.mailengine.mailengine.entity.PasswordResetToken;
import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.ConflictException;
import com.mailengine.mailengine.exception.UnauthorizedException;
import com.mailengine.mailengine.repository.AccountRepository;
import com.mailengine.mailengine.repository.EmailVerificationTokenRepository;
import com.mailengine.mailengine.repository.PasswordResetTokenRepository;
import com.mailengine.mailengine.repository.UserRepository;
import com.mailengine.mailengine.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional
public class AuthService {

    private static final int MAX_FAILED_ATTEMPTS = 5;
    private static final int LOCKOUT_MINUTES = 15;

    private final UserRepository userRepository;
    private final AccountRepository accountRepository;
    private final EmailVerificationTokenRepository verificationTokenRepository;
    private final PasswordResetTokenRepository passwordResetTokenRepository;
    private final JwtService jwtService;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;

    // ─────────────────────────────────────────────────────────────────────────────
    // REGISTER
    // ─────────────────────────────────────────────────────────────────────────────

    public void register(RegisterRequest request) {
        if (userRepository.existsByEmail(request.getEmail())) {
            throw new ConflictException("Email already in use");
        }

        Account account = new Account();
        account.setCompanyName(request.getCompanyName());
        accountRepository.save(account);

        User user = new User();
        user.setName(request.getName());
        user.setEmail(request.getEmail());
        user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        user.setRole(Role.admin);
        user.setAccount(account);
        user.setEmailVerified(false);
        userRepository.save(user);

        String token = UUID.randomUUID().toString();
        verificationTokenRepository.save(
                new EmailVerificationToken(token, user, Instant.now().plus(24, ChronoUnit.HOURS)));

        emailService.sendVerificationEmail(user.getEmail(), token);
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // VERIFY EMAIL (IDEMPOTENT) – FIXED GETTER
    // ─────────────────────────────────────────────────────────────────────────────

    public void verifyEmail(String token) {
        EmailVerificationToken evt = verificationTokenRepository.findByToken(token)
                .orElseThrow(() -> new BadRequestException("Invalid or expired verification link"));

        if (evt.isUsed() || evt.isExpired()) {
            throw new BadRequestException("Verification link has expired or already been used");
        }

        User user = evt.getUser();

        // If already verified, just consume the token and succeed.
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

    // ─────────────────────────────────────────────────────────────────────────────
    // LOGIN
    // ─────────────────────────────────────────────────────────────────────────────

    public AuthResponse login(LoginRequest request) {
        User user = userRepository.findByEmail(request.getEmail())
                .orElseThrow(() -> new UnauthorizedException("Invalid email or password"));

        if (user.isLocked()) {
            throw new UnauthorizedException("Account locked, try again later");
        }

        if (!passwordEncoder.matches(request.getPassword(), user.getPasswordHash())) {
            int attempts = user.getFailedLoginAttempts() + 1;
            user.setFailedLoginAttempts(attempts);
            if (attempts >= MAX_FAILED_ATTEMPTS) {
                user.setLockedUntil(Instant.now().plus(LOCKOUT_MINUTES, ChronoUnit.MINUTES));
            }
            userRepository.save(user);
            throw new UnauthorizedException("Invalid email or password");
        }

        user.setFailedLoginAttempts(0);
        user.setLockedUntil(null);
        user.setLastLogin(Instant.now());
        userRepository.save(user);

        String token = jwtService.generateToken(user);
        long expiration = jwtService.getExpirationTime();

        return new AuthResponse(
                token,
                new AuthResponse.UserDto(user.getId(), user.getName(), user.getEmail(), user.getRole()),
                expiration
        );
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // CHANGE PASSWORD (AUTHENTICATED)
    // ─────────────────────────────────────────────────────────────────────────────

    public void changePassword(ChangePasswordRequest request) {
        User user = getCurrentUser();

        if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPasswordHash())) {
            throw new BadRequestException("Current password is incorrect");
        }

        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        user.setMustChangePwd(false);
        userRepository.save(user);
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // FORGOT PASSWORD
    // ─────────────────────────────────────────────────────────────────────────────

    public void forgotPassword(ForgotPasswordRequest request) {
        userRepository.findByEmail(request.getEmail()).ifPresent(user -> {
            passwordResetTokenRepository.deleteByUserId(user.getId());

            String token = UUID.randomUUID().toString();
            passwordResetTokenRepository.save(
                    new PasswordResetToken(token, user, Instant.now().plus(1, ChronoUnit.HOURS)));

            emailService.sendPasswordResetEmail(user.getEmail(), token);
        });
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // RESET PASSWORD
    // ─────────────────────────────────────────────────────────────────────────────

    public void resetPassword(ResetPasswordRequest request) {
        PasswordResetToken prt = passwordResetTokenRepository.findByToken(request.getToken())
                .orElseThrow(() -> new BadRequestException("Invalid or expired reset link"));

        if (prt.isUsed() || prt.isExpired()) {
            throw new BadRequestException("Reset link has expired or already been used");
        }

        User user = prt.getUser();
        user.setPasswordHash(passwordEncoder.encode(request.getNewPassword()));
        user.setMustChangePwd(false);
        userRepository.save(user);

        prt.setUsed(true);
        passwordResetTokenRepository.save(prt);
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // HELPERS
    // ─────────────────────────────────────────────────────────────────────────────

    private User getCurrentUser() {
        return (User) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
    }
}