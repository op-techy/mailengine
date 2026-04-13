package com.mailengine.mailengine.security;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.List;

/**
 * Spring Security configuration for the MailEngine API.
 *
 * <p>Security model:
 * <ul>
 *   <li>JWT-based, stateless authentication — no server-side sessions.</li>
 *   <li>The {@link JwtAuthFilter} runs before Spring's authentication filter,
 *       extracts the JWT from the {@code Authorization: Bearer ...} header,
 *       validates it, and populates the {@code SecurityContext}.</li>
 *   <li>Public endpoints (auth, tracking, webhooks, Swagger) are permit-all.</li>
 *   <li>All other endpoints require a valid JWT.</li>
 * </ul>
 *
 * <p>Passwords are hashed with BCrypt (work factor 10 by default), which is
 * suitable for production use.
 */
@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;

    /**
     * Configures CORS at the Spring Security layer.
     *
     * <p>This ensures that pre-flight OPTIONS requests from allowed origins are handled
     * before they hit the JWT filter (which would reject them with a 401).
     *
     * <p>Allowed origins include localhost for development and the current ngrok domain.
     *
     * @return a CORS configuration source applied to all paths
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration configuration = new CorsConfiguration();
        configuration.setAllowedOriginPatterns(List.of("*")); // Allows all origins (use patterns, not "*" with credentials)
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }

    /**
     * Defines the security filter chain: which endpoints are public, which require
     * authentication, and how JWT authentication is applied.
     *
     * <p>Permit-all routes:
     * <ul>
     *   <li>{@code /api/auth/**} — registration, login, email verification, password reset</li>
     *   <li>{@code /track/**}   — open/click/unsubscribe tracking (hit by email clients)</li>
     *   <li>{@code /webhooks/**} — AWS SNS SES event webhook (hit by Amazon)</li>
     *   <li>{@code /v3/api-docs/**}, {@code /swagger-ui/**} — Swagger documentation</li>
     *   <li>{@code /error}      — Spring Boot error page</li>
     * </ul>
     *
     * @param http the {@link HttpSecurity} builder
     * @return the configured security filter chain
     * @throws Exception if configuration fails
     */
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(AbstractHttpConfigurer::disable)       // REST APIs don't use CSRF tokens
                .formLogin(AbstractHttpConfigurer::disable)  // No form-based login
                .httpBasic(AbstractHttpConfigurer::disable)  // No HTTP Basic auth
                .sessionManagement(session -> session
                        // Stateless — no HttpSession; JWT is re-validated on every request
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(
                                "/api/auth/**",
                                "/track/**",          // Open, click, unsubscribe — no auth
                                "/webhooks/**",       // AWS SNS — no auth
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html",
                                "/error",
                                "/actuator/health",
                                "/ready"
                        ).permitAll()
                        .anyRequest().authenticated() // Everything else requires a valid JWT
                )
                // Run JWT validation before Spring's default username/password filter
                .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }

    /**
     * Registers BCrypt as the application's password encoder.
     * Used by {@link com.mailengine.mailengine.service.AuthService} for hashing
     * and by Spring Security for verification.
     *
     * @return a {@link BCryptPasswordEncoder} with default strength (10 rounds)
     */
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * Exposes the {@link AuthenticationManager} as a bean so
     * {@link com.mailengine.mailengine.service.AuthService} can programmatically
     * authenticate users during login.
     *
     * @param config auto-configured by Spring Security
     * @return the application's authentication manager
     * @throws Exception if retrieval fails
     */
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration config)
            throws Exception {
        return config.getAuthenticationManager();
    }
}