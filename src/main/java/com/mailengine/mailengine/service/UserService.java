package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.InviteUserRequest;
import com.mailengine.mailengine.dto.request.UpdateRoleRequest;
import com.mailengine.mailengine.dto.response.UserResponse;
import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.exception.BadRequestException;
import com.mailengine.mailengine.exception.ConflictException;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.repository.UserRepository;
import com.mailengine.mailengine.security.SecurityUtils;
import com.mailengine.mailengine.util.TemporaryPasswords;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

@Service
@RequiredArgsConstructor
@Transactional
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;

    @Transactional(readOnly = true)
    public List<UserResponse> getUsers() {
        return userRepository.findAll().stream().map(this::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public UserResponse getUserById(Long id) {
        return toResponse(findOrThrow(id));
    }

    public UserResponse inviteUser(InviteUserRequest request) {
        User current = requireAdmin("Only admins can invite users");
        String email = request.getEmail().trim().toLowerCase(Locale.ROOT);
        if (userRepository.existsByEmailIgnoreCase(email)) {
            throw new ConflictException("A user with this email already exists");
        }

        String tempPassword = TemporaryPasswords.generate();

        User invited = new User();
        invited.setName(request.getName());
        invited.setEmail(email);
        invited.setPasswordHash(passwordEncoder.encode(tempPassword));
        invited.setRole(request.getRole());
        invited.setInvitedBy(current);
        invited.setEmailVerified(true);
        invited.setMustChangePwd(true);
        invited.setTempPasswordExpiresAt(Instant.now().plus(TemporaryPasswords.INVITE_VALIDITY));
        userRepository.save(invited);

        emailService.sendInvitationEmail(email, tempPassword, current.getName());
        return toResponse(invited);
    }

    public UserResponse updateRole(Long id, UpdateRoleRequest request) {
        User current = requireAdmin("Only admins can change roles");
        if (current.getId().equals(id)) {
            throw new BadRequestException("You cannot change your own role");
        }
        User target = findOrThrow(id);
        target.setRole(request.getRole());
        return toResponse(userRepository.save(target));
    }

    public void deleteUser(Long id) {
        User current = requireAdmin("Only admins can delete users");
        if (current.getId().equals(id)) {
            throw new BadRequestException("You cannot delete your own account");
        }
        User target = findOrThrow(id);
        userRepository.clearInvitedBy(target.getId());
        userRepository.delete(target);
    }

    /**
     * Gives the user a new temporary password, emailed to them, that they must change at their next login. Their
     * current sessions end at once.
     */
    public void adminResetPassword(Long id) {
        User current = requireAdmin("Only admins can reset user passwords");
        User target = findOrThrow(id);
        String tempPassword = TemporaryPasswords.generate();
        target.setPasswordHash(passwordEncoder.encode(tempPassword));
        target.setMustChangePwd(true);
        target.setTempPasswordExpiresAt(Instant.now().plus(TemporaryPasswords.ADMIN_RESET_VALIDITY));
        target.revokeTokens();
        userRepository.save(target);
        emailService.sendAdminPasswordResetEmail(target.getEmail(), tempPassword);
    }

    /**
     * Second line of defence behind SecurityConfig's /api/users/** rule, so these
     * operations stay admin-only even if they are called from somewhere else.
     */
    private User requireAdmin(String message) {
        User current = SecurityUtils.currentUser();
        if (current.getRole() != Role.admin) {
            throw new AccessDeniedException(message);
        }
        return current;
    }

    private User findOrThrow(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    private UserResponse toResponse(User user) {
        return new UserResponse(
                user.getId(), user.getName(), user.getEmail(), user.getRole(),
                user.getEmailVerified(), user.getMustChangePwd(),
                user.getLastLogin(), user.getCreatedAt());
    }
}