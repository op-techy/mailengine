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
import org.springframework.web.util.UrlPathHelper;

import java.io.IOException;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final String CHANGE_PASSWORD_PATH = "/api/auth/change-password";
    private static final UrlPathHelper URL_PATH_HELPER = new UrlPathHelper();

    private final JwtService jwtService;
    private final UserRepository userRepository;

    /**
     * Authenticates the request from its Bearer token. A token is refused when it is invalid or expired, or when
     * the user's tokens were revoked after it was issued (its version no longer matches). A user who must change
     * their password may only call the change-password endpoint; that path is compared within the application
     * (the URI minus the context path), so the check holds whatever the context path or servlet mapping.
     */
    @Override
    protected void doFilterInternal(
            @NonNull HttpServletRequest request,
            @NonNull HttpServletResponse response,
            @NonNull FilterChain filterChain
    ) throws ServletException, IOException {

        final String authHeader = request.getHeader("Authorization");

        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            filterChain.doFilter(request, response);
            return;
        }

        if (SecurityContextHolder.getContext().getAuthentication() != null) {
            filterChain.doFilter(request, response);
            return;
        }

        final String jwt = authHeader.substring(7);

        try {
            JwtService.TokenClaims claims = jwtService.parse(jwt);
            User user = userRepository.findById(claims.userId())
                    .orElseThrow(() -> new RuntimeException("User not found"));

            int currentVersion = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
            if (claims.tokenVersion() != currentVersion) {
                sendUnauthorized(response, "Invalid or expired token");
                return;
            }

            if (Boolean.TRUE.equals(user.getMustChangePwd())) {
                if (!CHANGE_PASSWORD_PATH.equals(URL_PATH_HELPER.getPathWithinApplication(request))) {
                    sendForbidden(response, "Password change required before continuing");
                    return;
                }
            }

            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
            SecurityContextHolder.getContext().setAuthentication(authentication);

            log.debug("Authenticated user: {} role: {}", user.getEmail(), user.getRole());

        } catch (Exception e) {
            log.debug("JWT auth failed for {}: {}", request.getRequestURI(), e.getMessage());
            sendUnauthorized(response, "Invalid or expired token");
            return;
        }

        filterChain.doFilter(request, response);
    }

    private void sendUnauthorized(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
    }

    private void sendForbidden(HttpServletResponse response, String message) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter().write("{\"message\":\"" + message + "\"}");
    }
}