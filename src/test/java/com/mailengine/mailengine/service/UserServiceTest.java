package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.InviteUserRequest;
import com.mailengine.mailengine.dto.request.UpdateRoleRequest;
import com.mailengine.mailengine.dto.response.UserResponse;
import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.ConflictException;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.exception.UnauthorizedException;
import com.mailengine.mailengine.repository.UserRepository;
import com.mailengine.mailengine.support.Requests;
import com.mailengine.mailengine.support.TestUsers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserServiceTest {

    @Mock UserRepository userRepository;
    @Mock EmailService emailService;

    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(4);
    private UserService userService;
    private User admin;

    @BeforeEach
    void setUp() {
        userService = new UserService(userRepository, passwordEncoder, emailService);
        admin = TestUsers.user(1L, Role.admin);
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    // ── Non-admins are refused everything, and nothing changes ──────────────

    @Nested
    class NonAdmin {

        @ParameterizedTest
        @EnumSource(value = Role.class, names = {"editor", "viewer"})
        void cannotInvite(Role role) {
            assertDeniedWithoutSideEffects(role, () -> userService.inviteUser(invite("x@example.com", Role.admin)));
        }

        @ParameterizedTest
        @EnumSource(value = Role.class, names = {"editor", "viewer"})
        void cannotChangeRoles(Role role) {
            assertDeniedWithoutSideEffects(role, () -> userService.updateRole(9L, roleChange(Role.admin)));
        }

        @ParameterizedTest
        @EnumSource(value = Role.class, names = {"editor", "viewer"})
        void cannotPromoteThemselves(Role role) {
            User self = TestUsers.user(5L, role);
            Requests.authenticateAs(self);

            assertThatThrownBy(() -> userService.updateRole(5L, roleChange(Role.admin)))
                    .isInstanceOf(AccessDeniedException.class);
            assertThat(self.getRole()).isEqualTo(role);
        }

        @ParameterizedTest
        @EnumSource(value = Role.class, names = {"editor", "viewer"})
        void cannotDelete(Role role) {
            assertDeniedWithoutSideEffects(role, () -> userService.deleteUser(9L));
        }

        @ParameterizedTest
        @EnumSource(value = Role.class, names = {"editor", "viewer"})
        void cannotResetOthersPasswords(Role role) {
            assertDeniedWithoutSideEffects(role, () -> userService.adminResetPassword(9L));
        }

        private void assertDeniedWithoutSideEffects(Role role, Executable action) {
            Requests.authenticateAs(TestUsers.user(5L, role));

            assertThatThrownBy(action::execute).isInstanceOf(AccessDeniedException.class);
            verifyNoInteractions(userRepository, emailService);
        }
    }

    @Test
    void adminOperationsWithoutAuthenticationAreUnauthorized() {
        assertThatThrownBy(() -> userService.deleteUser(9L)).isInstanceOf(UnauthorizedException.class);
        assertThatThrownBy(() -> userService.inviteUser(invite("x@example.com", Role.viewer)))
                .isInstanceOf(UnauthorizedException.class);
        verifyNoInteractions(userRepository, emailService);
    }

    // ── Invite ──────────────────────────────────────────────────────────────

    @Nested
    class Invite {

        @BeforeEach
        void asAdmin() {
            Requests.authenticateAs(admin);
        }

        @Test
        void createsVerifiedUserWhoMustChangePasswordAndEmailsTempPassword() {
            UserResponse response = userService.inviteUser(invite("  New.Person@Example.COM ", Role.editor));

            ArgumentCaptor<User> saved = ArgumentCaptor.forClass(User.class);
            verify(userRepository).save(saved.capture());
            User invited = saved.getValue();
            assertThat(invited.getEmail()).isEqualTo("new.person@example.com");
            assertThat(invited.getRole()).isEqualTo(Role.editor);
            assertThat(invited.getEmailVerified()).isTrue();
            assertThat(invited.getMustChangePwd()).isTrue();
            assertThat(invited.getInvitedBy()).isSameAs(admin);
            assertThat(response.getEmail()).isEqualTo("new.person@example.com");

            ArgumentCaptor<String> tempPassword = ArgumentCaptor.forClass(String.class);
            verify(emailService).sendInvitationEmail(eq("new.person@example.com"), tempPassword.capture(),
                    eq(admin.getName()));
            assertThat(tempPassword.getValue()).matches("[A-HJ-NP-Za-km-z2-9]{16}");
            assertThat(invited.getTempPasswordExpiresAt())
                    .isCloseTo(Instant.now().plus(Duration.ofDays(7)), within(Duration.ofMinutes(1)));
            assertThat(invited.getPasswordHash())
                    .as("temp password must be stored hashed, never in plain text")
                    .isNotEqualTo(tempPassword.getValue());
            assertThat(passwordEncoder.matches(tempPassword.getValue(), invited.getPasswordHash())).isTrue();
        }

        @Test
        void tempPasswordsDifferPerInvite() {
            userService.inviteUser(invite("a@example.com", Role.viewer));
            userService.inviteUser(invite("b@example.com", Role.viewer));

            ArgumentCaptor<String> temp = ArgumentCaptor.forClass(String.class);
            verify(emailService, times(2)).sendInvitationEmail(anyString(), temp.capture(), anyString());
            assertThat(temp.getAllValues()).doesNotHaveDuplicates();
        }

        @Test
        void duplicateEmailIsRejectedRegardlessOfCase() {
            when(userRepository.existsByEmailIgnoreCase("taken@example.com")).thenReturn(true);

            assertThatThrownBy(() -> userService.inviteUser(invite("TAKEN@example.com", Role.viewer)))
                    .isInstanceOf(ConflictException.class);
            verify(userRepository, never()).save(any());
            verifyNoInteractions(emailService);
        }
    }

    // ── Role changes, deletion, password reset ──────────────────────────────

    @Nested
    class AdminActions {

        @BeforeEach
        void asAdmin() {
            Requests.authenticateAs(admin);
        }

        @Test
        void adminCanChangeAnotherUsersRole() {
            User target = TestUsers.user(9L, Role.viewer);
            when(userRepository.findById(9L)).thenReturn(Optional.of(target));
            when(userRepository.save(target)).thenReturn(target);

            assertThat(userService.updateRole(9L, roleChange(Role.editor)).getRole()).isEqualTo(Role.editor);
        }

        @Test
        void adminCannotChangeOwnRoleSoAnAdminAlwaysRemains() {
            assertThatThrownBy(() -> userService.updateRole(1L, roleChange(Role.viewer)))
                    .isInstanceOf(BadRequestException.class);
            assertThat(admin.getRole()).isEqualTo(Role.admin);
            verify(userRepository, never()).save(any());
        }

        @Test
        void adminCannotDeleteSelf() {
            assertThatThrownBy(() -> userService.deleteUser(1L)).isInstanceOf(BadRequestException.class);
            verify(userRepository, never()).delete(any());
        }

        @Test
        void missingUsersAreNotFound() {
            when(userRepository.findById(404L)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> userService.updateRole(404L, roleChange(Role.viewer)))
                    .isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> userService.deleteUser(404L)).isInstanceOf(ResourceNotFoundException.class);
            assertThatThrownBy(() -> userService.adminResetPassword(404L))
                    .isInstanceOf(ResourceNotFoundException.class);
            verifyNoInteractions(emailService);
        }

        @Test
        void deleteDetachesInviteesBeforeRemovingTheUser() {
            User inviter = TestUsers.user(9L, Role.editor);
            when(userRepository.findById(9L)).thenReturn(Optional.of(inviter));

            userService.deleteUser(9L);

            InOrder order = inOrder(userRepository);
            order.verify(userRepository).clearInvitedBy(9L);
            order.verify(userRepository).delete(inviter);
        }

        @Test
        void adminResetIssuesHashedTempPasswordAndForcesChange() {
            User target = TestUsers.user(9L, Role.viewer);
            String oldHash = target.getPasswordHash();
            when(userRepository.findById(9L)).thenReturn(Optional.of(target));

            userService.adminResetPassword(9L);

            ArgumentCaptor<String> temp = ArgumentCaptor.forClass(String.class);
            verify(emailService).sendAdminPasswordResetEmail(eq(target.getEmail()), temp.capture());
            assertThat(target.getPasswordHash()).isNotEqualTo(oldHash).isNotEqualTo(temp.getValue());
            assertThat(passwordEncoder.matches(temp.getValue(), target.getPasswordHash())).isTrue();
            assertThat(target.getMustChangePwd()).isTrue();
            assertThat(temp.getValue()).matches("[A-HJ-NP-Za-km-z2-9]{16}");
            assertThat(target.getTempPasswordExpiresAt())
                    .isCloseTo(Instant.now().plus(Duration.ofHours(24)), within(Duration.ofMinutes(1)));
        }

        @Test
        void adminResetSignsTheUserOutEverywhere() {
            User target = TestUsers.user(9L, Role.viewer);
            when(userRepository.findById(9L)).thenReturn(Optional.of(target));

            userService.adminResetPassword(9L);

            assertThat(target.getTokenVersion()).isEqualTo(1);
        }

        @Test
        void listingReturnsEveryUser() {
            when(userRepository.findAll()).thenReturn(List.of(admin, TestUsers.user(2L, Role.viewer)));

            assertThat(userService.getUsers()).extracting(UserResponse::getId).containsExactly(1L, 2L);
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────────

    private static InviteUserRequest invite(String email, Role role) {
        return Requests.build(InviteUserRequest.class, Map.of("name", "New Person", "email", email, "role", role));
    }

    private static UpdateRoleRequest roleChange(Role role) {
        return Requests.build(UpdateRoleRequest.class, Map.of("role", role));
    }
}
