package com.mailengine.mailengine.controller;

import com.mailengine.mailengine.dto.request.*;
import com.mailengine.mailengine.dto.response.AuthResponse;
import com.mailengine.mailengine.dto.response.MessageResponse;
import com.mailengine.mailengine.service.AuthService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Handles all authentication-related HTTP requests.
 *
 * <p>Base path: {@code /api/auth}
 * <p>All endpoints in this controller are publicly accessible (no JWT required).
 * They are listed in the permit-all rules in
 * {@link com.mailengine.mailengine.security.SecurityConfig}.
 *
 * <p>Flows supported:
 * <ul>
 *   <li>Registration + email verification</li>
 *   <li>Login (returns JWT)</li>
 *   <li>Change password (authenticated user)</li>
 *   <li>Forgot/reset password (token-based, unauthenticated)</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    /**
     * Self-registration is disabled: this is a single-organisation install, and admins invite users
     * ({@code POST /api/users/invite}). Kept so old clients get a clear 400 instead of a 404.
     *
     * <p>POST /api/auth/register
     *
     * @param request ignored
     * @return 400 with an explanation
     */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> register(@RequestBody RegisterRequest request) {
        return Map.of("message", "Self-registration is disabled. Contact your administrator.");
    }

    /**
     * Verifies a user's email address via a GET request (link in email).
     *
     * <p>GET /api/auth/verify-email?token={token}
     *
     * <p>This is the endpoint the verification email links to. The browser opens
     * it directly, so it must be a GET request.
     *
     * @param token the UUID verification token from the email link
     * @return success message on verification
     */
    @GetMapping("/verify-email")
    public Map<String, String> verifyEmailGet(@RequestParam("token") String token) {
        authService.verifyEmail(token);
        return Map.of("message", "Email verified successfully. You may now log in.");
    }

    /**
     * Verifies a user's email address via a POST request (programmatic use).
     *
     * <p>POST /api/auth/verify-email
     * <p>Body: {@code { "token": "uuid-token" }}
     *
     * @param body request body containing the token
     * @return success message on verification
     * @throws IllegalArgumentException if token is missing from the body
     */
    @PostMapping("/verify-email")
    public Map<String, String> verifyEmailPost(@RequestBody Map<String, String> body) {
        String token = body.get("token");
        if (token == null) {
            throw new IllegalArgumentException("Token is required");
        }
        authService.verifyEmail(token);
        return Map.of("message", "Email verified successfully. You may now log in.");
    }

    /**
     * Authenticates a user and returns a JWT token.
     *
     * <p>POST /api/auth/login
     *
     * <p>Enforces brute-force protection: after 5 consecutive failures from the
     * same account, the account is locked for 15 minutes.
     * The error message never reveals whether it was the email or password that
     * was wrong (prevents account enumeration).
     *
     * @param request login credentials: email, password
     * @return {@link AuthResponse} containing the JWT, user details, and expiry
     */
    @PostMapping("/login")
    public AuthResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    /**
     * Changes the currently authenticated user's password.
     *
     * <p>POST /api/auth/change-password
     *
     * <p>Requires a valid JWT. The user must supply their current password to
     * prevent account takeover if an attacker already has a session.
     *
     * @param request current password and desired new password
     * <p>Signs the user out everywhere (all earlier tokens stop working) and returns a new token,
     * with the same fields as login, next to the message.
     *
     * @return success message and the new token
     */
    @PostMapping("/change-password")
    public Map<String, Object> changePassword(@Valid @RequestBody ChangePasswordRequest request) {
        AuthResponse fresh = authService.changePassword(request);
        // Every earlier token, this request's included, stops working: the client must keep the new one
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", "Password changed");
        body.put("token", fresh.token());
        body.put("user", fresh.user());
        body.put("expiresIn", fresh.expiresIn());
        body.put("mustChangePassword", fresh.mustChangePassword());
        return body;
    }

    /**
     * Initiates the forgot-password flow by sending a reset link.
     *
     * <p>POST /api/auth/forgot-password
     *
     * <p>Always returns the same message regardless of whether the email exists —
     * this prevents account enumeration (an attacker cannot discover registered emails).
     *
     * @param request the user's email address
     * @return a neutral confirmation message
     */
    @PostMapping("/forgot-password")
    public Map<String, String> forgotPassword(@Valid @RequestBody ForgotPasswordRequest request) {
        authService.forgotPassword(request);
        return Map.of("message", "If this email exists, a reset link has been sent.");
    }

    /**
     * Resets the user's password using the token from the reset email.
     *
     * <p>POST /api/auth/reset-password
     *
     * <p>The token is single-use and expires after 1 hour.
     *
     * @param request the reset token and the desired new password
     * @return success message
     */
    @PostMapping("/reset-password")
    public Map<String, String> resetPassword(@Valid @RequestBody ResetPasswordRequest request) {
        authService.resetPassword(request);
        return Map.of("message", "Password reset successfully");
    }
}
