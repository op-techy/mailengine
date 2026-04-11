package com.mailengine.mailengine.security;

import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.repository.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Spring Security filter that extracts and validates the JWT on every HTTP request.
 *
 * <p>This filter runs once per request (extends {@link OncePerRequestFilter}),
 * before Spring's built-in {@code UsernamePasswordAuthenticationFilter}.
 *
 * <p>Flow:
 * <ol>
 *   <li>Read the {@code Authorization: Bearer {token}} header.</li>
 *   <li>If absent or not a Bearer token → skip and let the request through
 *       (public endpoints will be served; protected endpoints will be rejected
 *       later by the authorization rules in {@link SecurityConfig}).</li>
 *   <li>Validate the JWT using {@link JwtService}.</li>
 *   <li>Look up the user by ID extracted from the token subject.</li>
 *   <li>Set the {@link org.springframework.security.core.Authentication} in
 *       the {@link SecurityContextHolder} so the rest of the application
 *       can access the authenticated user via
 *       {@code SecurityContextHolder.getContext().getAuthentication().getPrincipal()}.</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    private final JwtService jwtService;
    private final UserRepository userRepository;

    /**
     * Core filter logic — validates the JWT and populates the security context.
     *
     * @param request     the incoming HTTP request
     * @param response    the HTTP response (not modified by this filter)
     * @param filterChain the remaining filter chain to invoke
     * @throws ServletException if a servlet error occurs
     * @throws IOException      if an I/O error occurs
     */
    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {

        final String authHeader = request.getHeader("Authorization");

        // No Authorization header or not a Bearer token — skip JWT processing
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        // Already authenticated (e.g. by a previous filter in the chain) — skip
        if (SecurityContextHolder.getContext().getAuthentication() != null) {
            filterChain.doFilter(request, response);
            return;
        }

        // Extract the token (everything after "Bearer ")
        final String jwt = authHeader.substring(7);

        try {
            if (!jwtService.isTokenValid(jwt)) {
                // Invalid or expired token — continue without setting authentication.
                // The authorization rules will reject the request if the endpoint requires auth.
                filterChain.doFilter(request, response);
                return;
            }

            // Extract user ID from token subject and look up the user
            String userId = jwtService.extractUserId(jwt);
            User user = userRepository.findById(Long.parseLong(userId))
                    .orElseThrow(() -> new RuntimeException("User not found"));

            // Populate the SecurityContext so controllers can call getAuthentication().getPrincipal()
            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);

            log.debug("Authenticated user: {} role: {}", user.getEmail(), user.getRole());

        } catch (Exception e) {
            // Log but don't throw — let the request continue without authentication
            log.debug("JWT authentication failed for {}: {}", request.getRequestURI(), e.getMessage());
        }

        filterChain.doFilter(request, response);
    }
}
