package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.ChangePasswordRequest;
import com.mailengine.mailengine.dto.request.ForgotPasswordRequest;
import com.mailengine.mailengine.dto.request.LoginRequest;
import com.mailengine.mailengine.dto.request.RegisterRequest;
import com.mailengine.mailengine.dto.request.ResetPasswordRequest;
import com.mailengine.mailengine.dto.response.AuthResponse;
import com.mailengine.mailengine.entity.EmailVerificationToken;
import com.mailengine.mailengine.entity.PasswordResetToken;
import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.UnauthorizedException;
import com.mailengine.mailengine.repository.EmailVerificationTokenRepository;
import com.mailengine.mailengine.repository.PasswordResetTokenRepository;
import com.mailengine.mailengine.repository.UserRepository;
import com.mailengine.mailengine.security.JwtService;
import com.mailengine.mailengine.security.TokenHashing;
import com.mailengine.mailengine.support.Requests;
import com.mailengine.mailengine.support.TestUsers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    private static final String PASSWORD = "CorrectHorse1!";

    @Mock UserRepository userRepository;
    @Mock EmailVerificationTokenRepository verificationTokenRepository;
    @Mock PasswordResetTokenRepository passwordResetTokenRepository;
    @Mock JwtService jwtService;
    @Mock EmailService emailService;

    /** Real encoder (cheap cost factor) so hashing behaviour is genuinely exercised. */
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);
    private AuthService authService;
    private User user;

    @BeforeEach
    void setUp() {
        authService = new AuthService(userRepository, verificationTokenRepository,
                passwordResetTokenRepository, jwtService, passwordEncoder, emailService);
        user = TestUsers.user(1L, Role.editor);
        user.setEmail("editor@example.com");
        user.setPasswordHash(passwordEncoder.encode(PASSWORD));
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // ── Login ───────────────────────────────────────────────────────────────

    @Nested
    class Login {

        @Test
        void successReturnsTokenAndResetsCounters() {
            user.setFailedLoginAttempts(3);
            givenUserExists();
            when(jwtService.generateToken(user)).thenReturn("jwt");
            when(jwtService.getExpirationTime()).thenReturn(3_600_000L);

            AuthResponse response = authService.login(login("editor@example.com", PASSWORD));

            assertThat(response.token()).isEqualTo("jwt");
            assertThat(response.expiresIn()).isEqualTo(3_600_000L);
            assertThat(response.mustChangePassword()).isFalse();
            assertThat(response.user().role()).isEqualTo(Role.editor);
            assertThat(user.getFailedLoginAttempts()).isZero();
            assertThat(user.getLockedUntil()).isNull();
            assertThat(user.getLastLogin()).isCloseTo(Instant.now(), within(Duration.ofSeconds(5)));
            verify(userRepository).save(user);
        }

        @Test
        void successReportsPendingPasswordChange() {
            user.setMustChangePwd(true);
            givenUserExists();
            when(jwtService.generateToken(user)).thenReturn("jwt");

            assertThat(authService.login(login("editor@example.com", PASSWORD)).mustChangePassword()).isTrue();
        }

        @ParameterizedTest
        @ValueSource(strings = {"EDITOR@example.com", "Editor@Example.COM", "  editor@example.com  "})
        void emailMatchIsCaseAndWhitespaceInsensitive(String typed) {
            givenUserExists();
            when(jwtService.generateToken(user)).thenReturn("jwt");

            assertThat(authService.login(login(typed, PASSWORD)).token()).isEqualTo("jwt");
        }

        @Test
        void unknownEmailGetsTheSameGenericMessage() {
            when(userRepository.findByEmailIgnoreCase(anyString())).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.login(login("nobody@example.com", PASSWORD)))
                    .isInstanceOf(UnauthorizedException.class)
                    .hasMessage("Invalid email or password");
            verifyNoInteractions(jwtService);
        }

        @Test
        void wrongPasswordIncrementsCounterWithoutIssuingToken() {
            givenUserExists();

            assertThatThrownBy(() -> authService.login(login("editor@example.com", "wrong-password")))
                    .isInstanceOf(UnauthorizedException.class)
                    .hasMessage("Invalid email or password");
            assertThat(user.getFailedLoginAttempts()).isEqualTo(1);
            assertThat(user.getLockedUntil()).isNull();
            verifyNoInteractions(jwtService);
        }

        @Test
        void fifthConsecutiveFailureLocksAccountForFifteenMinutes() {
            user.setFailedLoginAttempts(4);
            givenUserExists();

            assertThatThrownBy(() -> authService.login(login("editor@example.com", "wrong-password")))
                    .isInstanceOf(UnauthorizedException.class);

            assertThat(user.getFailedLoginAttempts()).isEqualTo(5);
            assertThat(user.getLockedUntil())
                    .isCloseTo(Instant.now().plus(Duration.ofMinutes(15)), within(Duration.ofSeconds(5)));
        }

        @Test
        void lockedAccountRejectsEvenTheCorrectPassword() {
            user.setFailedLoginAttempts(5);
            user.setLockedUntil(Instant.now().plus(Duration.ofMinutes(10)));
            givenUserExists();

            assertThatThrownBy(() -> authService.login(login("editor@example.com", PASSWORD)))
                    .isInstanceOf(UnauthorizedException.class)
                    .hasMessageContaining("locked");
            verifyNoInteractions(jwtService);
            verify(userRepository, never()).save(any());
        }

        @Test
        void expiredLockGivesAFreshSetOfAttempts() {
            user.setFailedLoginAttempts(5);
            user.setLockedUntil(Instant.now().minus(Duration.ofMinutes(1)));
            givenUserExists();

            assertThatThrownBy(() -> authService.login(login("editor@example.com", "one-typo")))
                    .isInstanceOf(UnauthorizedException.class)
                    .hasMessage("Invalid email or password");

            assertThat(user.getFailedLoginAttempts()).isEqualTo(1);
            assertThat(user.isLocked()).as("a single typo after a lockout must not re-lock").isFalse();
        }

        @Test
        void expiredLockThenCorrectPasswordSucceeds() {
            user.setFailedLoginAttempts(5);
            user.setLockedUntil(Instant.now().minus(Duration.ofSeconds(1)));
            givenUserExists();
            when(jwtService.generateToken(user)).thenReturn("jwt");

            assertThat(authService.login(login("editor@example.com", PASSWORD)).token()).isEqualTo("jwt");
            assertThat(user.getFailedLoginAttempts()).isZero();
            assertThat(user.getLockedUntil()).isNull();
        }

        @Test
        void unverifiedAccountWithWrongPasswordLooksLikeAnyOtherFailure() {
            user.setEmailVerified(false);
            givenUserExists();

            assertThatThrownBy(() -> authService.login(login("editor@example.com", "wrong-password")))
                    .isInstanceOf(UnauthorizedException.class)
                    .hasMessage("Invalid email or password");
        }

        @Test
        void unverifiedAccountWithCorrectPasswordIsToldToVerify() {
            user.setEmailVerified(false);
            givenUserExists();

            assertThatThrownBy(() -> authService.login(login("editor@example.com", PASSWORD)))
                    .isInstanceOf(UnauthorizedException.class)
                    .hasMessageContaining("verify your email");
            verifyNoInteractions(jwtService);
        }

        @Test
        void expiredTemporaryPasswordIsRefusedWithoutCountingAsAFailure() {
            user.setMustChangePwd(true);
            user.setTempPasswordExpiresAt(Instant.now().minusSeconds(1));
            givenUserExists();

            assertThatThrownBy(() -> authService.login(login("editor@example.com", PASSWORD)))
                    .isInstanceOf(UnauthorizedException.class)
                    .hasMessage("Temporary password has expired. Ask an administrator for a new one.");
            assertThat(user.getFailedLoginAttempts()).isZero();
            verifyNoInteractions(jwtService);
        }

        @Test
        void expiredTemporaryPasswordStillGetsTheGenericMessageWhenWrong() {
            user.setMustChangePwd(true);
            user.setTempPasswordExpiresAt(Instant.now().minusSeconds(1));
            givenUserExists();

            assertThatThrownBy(() -> authService.login(login("editor@example.com", "wrong-password")))
                    .isInstanceOf(UnauthorizedException.class)
                    .hasMessage("Invalid email or password");
        }

        @Test
        void unexpiredTemporaryPasswordLogsIn() {
            user.setMustChangePwd(true);
            user.setTempPasswordExpiresAt(Instant.now().plus(Duration.ofHours(1)));
            givenUserExists();
            when(jwtService.generateToken(user)).thenReturn("jwt");

            assertThat(authService.login(login("editor@example.com", PASSWORD)).mustChangePassword()).isTrue();
        }

        /** Like the seeded admin: a temporary password with no expiry recorded. */
        @Test
        void temporaryPasswordWithoutExpiryLogsIn() {
            user.setMustChangePwd(true);
            givenUserExists();
            when(jwtService.generateToken(user)).thenReturn("jwt");

            assertThat(authService.login(login("editor@example.com", PASSWORD)).token()).isEqualTo("jwt");
        }

        private void givenUserExists() {
            when(userRepository.findByEmailIgnoreCase("editor@example.com")).thenReturn(Optional.of(user));
        }
    }

    // ── Change password ─────────────────────────────────────────────────────

    @Nested
    class ChangePassword {

        @Test
        void successStoresNewHashAndClearsForcedChange() {
            user.setMustChangePwd(true);
            user.setTempPasswordExpiresAt(Instant.now().plus(Duration.ofHours(1)));
            Requests.authenticateAs(user);

            authService.changePassword(change(PASSWORD, "BrandNewPass9"));
            assertThat(user.getTempPasswordExpiresAt()).isNull();

            assertThat(passwordEncoder.matches("BrandNewPass9", user.getPasswordHash())).isTrue();
            assertThat(user.getPasswordHash()).isNotEqualTo("BrandNewPass9");
            assertThat(user.getMustChangePwd()).isFalse();
            verify(userRepository).save(user);
        }

        @Test
        void changeSignsOutEverySessionAndReturnsAFreshToken() {
            Requests.authenticateAs(user);
            int before = user.getTokenVersion();
            when(jwtService.generateToken(user)).thenAnswer(i -> "token-v" + user.getTokenVersion());

            AuthResponse fresh = authService.changePassword(change(PASSWORD, "BrandNewPass9"));

            assertThat(user.getTokenVersion()).isEqualTo(before + 1);
            assertThat(fresh.token()).as("issued after the version was raised").isEqualTo("token-v" + (before + 1));
            assertThat(fresh.mustChangePassword()).isFalse();
        }

        @Test
        void wrongCurrentPasswordIsRejected() {
            Requests.authenticateAs(user);
            String before = user.getPasswordHash();

            assertThatThrownBy(() -> authService.changePassword(change("not-it", "BrandNewPass9")))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("Current password is incorrect");
            assertThat(user.getPasswordHash()).isEqualTo(before);
            verifyNoInteractions(userRepository);
        }

        @Test
        void reusingTheCurrentPasswordIsRejected() {
            user.setMustChangePwd(true);
            Requests.authenticateAs(user);

            assertThatThrownBy(() -> authService.changePassword(change(PASSWORD, PASSWORD)))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("different");
            assertThat(user.getMustChangePwd()).isTrue();
        }

        @Test
        void withoutAuthenticationIsUnauthorizedNotAClassCastException() {
            assertThatThrownBy(() -> authService.changePassword(change(PASSWORD, "BrandNewPass9")))
                    .isInstanceOf(UnauthorizedException.class);
        }

        @Test
        void anonymousPrincipalIsUnauthorizedNotAClassCastException() {
            SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                    "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

            assertThatThrownBy(() -> authService.changePassword(change(PASSWORD, "BrandNewPass9")))
                    .isInstanceOf(UnauthorizedException.class);
        }
    }

    // ── Forgot / reset password ─────────────────────────────────────────────

    @Nested
    class ForgotAndResetPassword {

        @Test
        void unknownEmailDoesNothingAndRevealsNothing() {
            when(userRepository.findByEmailIgnoreCase("ghost@example.com")).thenReturn(Optional.empty());

            authService.forgotPassword(forgot("ghost@example.com"));

            verifyNoInteractions(passwordResetTokenRepository, emailService);
        }

        /** Only the token's hash is stored, so someone who can read the database can't use the link. */
        @Test
        void knownEmailReplacesOldTokensAndMailsAOneHourToken() {
            when(userRepository.findByEmailIgnoreCase("editor@example.com")).thenReturn(Optional.of(user));

            authService.forgotPassword(forgot(" Editor@Example.com "));

            ArgumentCaptor<PasswordResetToken> saved = ArgumentCaptor.forClass(PasswordResetToken.class);
            verify(passwordResetTokenRepository).deleteByUserId(1L);
            verify(passwordResetTokenRepository).save(saved.capture());
            PasswordResetToken token = saved.getValue();
            assertThat(token.getUser()).isSameAs(user);
            assertThat(token.getExpiresAt())
                    .isCloseTo(Instant.now().plus(Duration.ofHours(1)), within(Duration.ofSeconds(5)));
            ArgumentCaptor<String> emailed = ArgumentCaptor.forClass(String.class);
            verify(emailService).sendPasswordResetEmail(eq("editor@example.com"), emailed.capture());
            assertThat(emailed.getValue()).hasSizeGreaterThanOrEqualTo(32);
            assertThat(token.getToken()).isEqualTo(TokenHashing.sha256Hex(emailed.getValue()))
                    .isNotEqualTo(emailed.getValue());
        }

        /** Every request gets the same answer, with no exception, even once the emails are limited. */
        @Test
        void resetEmailsToOneAddressAreLimitedWithoutChangingTheAnswer() {
            when(userRepository.findByEmailIgnoreCase("editor@example.com")).thenReturn(Optional.of(user));

            for (int i = 0; i < 5; i++) {
                authService.forgotPassword(forgot("editor@example.com"));
            }

            verify(emailService, times(3)).sendPasswordResetEmail(eq("editor@example.com"), anyString());
        }

        @Test
        void validTokenResetsPasswordOnceAndClearsForcedChange() {
            user.setMustChangePwd(true);
            user.setTempPasswordExpiresAt(Instant.now().minusSeconds(1));
            PasswordResetToken token = new PasswordResetToken("tok", user, Instant.now().plusSeconds(600));
            when(passwordResetTokenRepository.findByToken(TokenHashing.sha256Hex("tok"))).thenReturn(Optional.of(token));

            authService.resetPassword(reset("tok", "BrandNewPass9"));

            assertThat(passwordEncoder.matches("BrandNewPass9", user.getPasswordHash())).isTrue();
            assertThat(user.getMustChangePwd()).isFalse();
            assertThat(user.getTempPasswordExpiresAt()).isNull();
            assertThat(token.isUsed()).isTrue();
            verify(passwordResetTokenRepository).save(token);
        }

        @Test
        void resetSignsOutEverySession() {
            int before = user.getTokenVersion();
            PasswordResetToken token = new PasswordResetToken("tok", user, Instant.now().plusSeconds(600));
            when(passwordResetTokenRepository.findByToken(TokenHashing.sha256Hex("tok"))).thenReturn(Optional.of(token));

            authService.resetPassword(reset("tok", "BrandNewPass9"));

            assertThat(user.getTokenVersion()).isEqualTo(before + 1);
        }

        @Test
        void unknownTokenIsRejected() {
            when(passwordResetTokenRepository.findByToken(TokenHashing.sha256Hex("nope"))).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.resetPassword(reset("nope", "BrandNewPass9")))
                    .isInstanceOf(BadRequestException.class);
            verifyNoInteractions(userRepository);
        }

        @Test
        void usedTokenCannotBeReplayed() {
            PasswordResetToken token = new PasswordResetToken("tok", user, Instant.now().plusSeconds(600));
            token.setUsed(true);
            when(passwordResetTokenRepository.findByToken(TokenHashing.sha256Hex("tok"))).thenReturn(Optional.of(token));
            String before = user.getPasswordHash();

            assertThatThrownBy(() -> authService.resetPassword(reset("tok", "BrandNewPass9")))
                    .isInstanceOf(BadRequestException.class);
            assertThat(user.getPasswordHash()).isEqualTo(before);
        }

        @Test
        void expiredTokenIsRejected() {
            PasswordResetToken token = new PasswordResetToken("tok", user, Instant.now().minusSeconds(1));
            when(passwordResetTokenRepository.findByToken(TokenHashing.sha256Hex("tok"))).thenReturn(Optional.of(token));

            assertThatThrownBy(() -> authService.resetPassword(reset("tok", "BrandNewPass9")))
                    .isInstanceOf(BadRequestException.class);
            verifyNoInteractions(userRepository);
        }
    }

    // ── Email verification & registration ──────────────────────────────────

    @Nested
    class VerificationAndRegistration {

        @Test
        void validTokenVerifiesEmailAndIsConsumed() {
            user.setEmailVerified(false);
            EmailVerificationToken token = new EmailVerificationToken("v", user, Instant.now().plusSeconds(600));
            when(verificationTokenRepository.findByToken(TokenHashing.sha256Hex("v"))).thenReturn(Optional.of(token));

            authService.verifyEmail("v");

            assertThat(user.getEmailVerified()).isTrue();
            assertThat(token.isUsed()).isTrue();
        }

        @Test
        void usedOrExpiredVerificationTokensAreRejected() {
            EmailVerificationToken used = new EmailVerificationToken("u", user, Instant.now().plusSeconds(600));
            used.setUsed(true);
            EmailVerificationToken expired = new EmailVerificationToken("e", user, Instant.now().minusSeconds(1));
            when(verificationTokenRepository.findByToken(TokenHashing.sha256Hex("u"))).thenReturn(Optional.of(used));
            when(verificationTokenRepository.findByToken(TokenHashing.sha256Hex("e"))).thenReturn(Optional.of(expired));
            when(verificationTokenRepository.findByToken(TokenHashing.sha256Hex("x"))).thenReturn(Optional.empty());

            assertThatThrownBy(() -> authService.verifyEmail("u")).isInstanceOf(BadRequestException.class);
            assertThatThrownBy(() -> authService.verifyEmail("e")).isInstanceOf(BadRequestException.class);
            assertThatThrownBy(() -> authService.verifyEmail("x")).isInstanceOf(BadRequestException.class);
            verifyNoInteractions(userRepository);
        }

        @Test
        void selfRegistrationIsAlwaysRejected() {
            RegisterRequest request = Requests.build(RegisterRequest.class, Map.of(
                    "name", "Mallory", "email", "m@example.com", "password", "Password123", "companyName", "X"));

            assertThatThrownBy(() -> authService.register(request))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("disabled");
            verifyNoInteractions(userRepository);
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static LoginRequest login(String email, String password) {
        return Requests.build(LoginRequest.class, Map.of("email", email, "password", password));
    }

    private static ChangePasswordRequest change(String current, String next) {
        return Requests.build(ChangePasswordRequest.class, Map.of("currentPassword", current, "newPassword", next));
    }

    private static ForgotPasswordRequest forgot(String email) {
        return Requests.build(ForgotPasswordRequest.class, Map.of("email", email));
    }

    private static ResetPasswordRequest reset(String token, String password) {
        return Requests.build(ResetPasswordRequest.class, Map.of("token", token, "newPassword", password));
    }
}
