package com.mailengine.mailengine.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;

/**
 * Limits the public auth endpoints per client IP, answering 429 with Retry-After when a client goes over:
 * <ul>
 *   <li>login: {@code app.rate-limit.login-per-minute} (default 20) per minute. The per-account lockout stops
 *       guessing one account's password; this stops one client trying many accounts, or keeping someone else's
 *       account locked.</li>
 *   <li>forgot-password, reset-password, verify-email: {@code app.rate-limit.account-emails-per-hour} (default 10)
 *       per hour, so nobody can flood inboxes or run up sending costs. AuthService also limits reset emails
 *       per address.</li>
 * </ul>
 * The client IP is {@code request.getRemoteAddr()}: behind a trusted proxy the server's forward-headers support
 * already resolves it from X-Forwarded-For, and a client can't fake it by sending the header itself.
 */
@Slf4j
@Component
public class AuthRateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter login;
    private final RateLimiter accountEmails;

    public AuthRateLimitFilter(@Value("${app.rate-limit.login-per-minute:20}") long loginPerMinute,
                               @Value("${app.rate-limit.account-emails-per-hour:10}") long accountEmailsPerHour) {
        this.login = new RateLimiter(loginPerMinute, Duration.ofMinutes(1));
        this.accountEmails = new RateLimiter(accountEmailsPerHour, Duration.ofHours(1));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        RateLimiter limiter = limiterFor(request);
        if (limiter != null) {
            long retryAfter = limiter.tryAcquire(request.getRemoteAddr());
            if (retryAfter > 0) {
                log.warn("Rate limit hit: {} {} from {}", request.getMethod(), request.getRequestURI(), request.getRemoteAddr());
                response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
                response.setHeader("Retry-After", String.valueOf(retryAfter));
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.getWriter().write("{\"message\":\"Too many requests. Try again in " + retryAfter + " seconds.\"}");
                return;
            }
        }
        chain.doFilter(request, response);
    }

    private RateLimiter limiterFor(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        boolean post = "POST".equals(request.getMethod());
        return switch (path) {
            case "/api/auth/login" -> post ? login : null;
            case "/api/auth/forgot-password", "/api/auth/reset-password" -> post ? accountEmails : null;
            case "/api/auth/verify-email" -> accountEmails;
            default -> null;
        };
    }
}
