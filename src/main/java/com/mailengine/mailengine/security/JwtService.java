package com.mailengine.mailengine.security;

import com.mailengine.mailengine.entity.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.io.Decoders;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.util.Date;

/**
 * Service for generating, parsing, and validating JSON Web Tokens (JWTs).
 *
 * <p>JWTs are used instead of server-side sessions to keep the API stateless.
 * Each JWT encodes the user's ID, role, and email as claims, signed with HMAC-SHA256
 * using the secret key from the environment. The JWT is valid until its expiry time.
 *
 * <p>Required environment variables:
 * <pre>
 *   JWT_SECRET     — base64-encoded HMAC-SHA256 secret key (at least 256 bits)
 *   JWT_EXPIRATION — token lifetime in milliseconds (e.g. 86400000 = 24 hours)
 * </pre>
 *
 * <p>Token structure (payload claims):
 * <ul>
 *   <li>{@code sub} — user ID (String, used as the JWT subject)</li>
 *   <li>{@code role} — user's role name (e.g. "admin")</li>
 *   <li>{@code email} — user's email address</li>
 *   <li>{@code ver} — the user's token version; changing the password raises it, which revokes the token</li>
 *   <li>{@code iat} — issued-at timestamp</li>
 *   <li>{@code exp} — expiry timestamp</li>
 * </ul>
 */
@Service
public class JwtService {

    /** The user's token version when the token was issued; see {@link User#revokeTokens()}. */
    static final String VERSION_CLAIM = "ver";

    /** Who a verified token belongs to, and the token version it was issued with. */
    public record TokenClaims(Long userId, int tokenVersion) {
    }

    /**
     * Verifies the token (signature and expiry) and reads its claims in one parse.
     *
     * <p>A token without a version, issued before versions existed, counts as version 0.
     *
     * @throws JwtException if the token is invalid or expired
     */
    public TokenClaims parse(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(getSigningKey())
                .build()
                .parseSignedClaims(token)
                .getPayload();
        Integer version = claims.get(VERSION_CLAIM, Integer.class);
        return new TokenClaims(Long.parseLong(claims.getSubject()), version == null ? 0 : version);
    }

    /** Base64-encoded HMAC-SHA256 signing key — sourced from {@code JWT_SECRET} env var. */
    @Value("${jwt.secret}")
    private String secretKey;

    /** Token lifetime in milliseconds — sourced from {@code JWT_EXPIRATION} env var. */
    @Value("${jwt.expiration}")
    private long expirationMs;

    /**
     * Generates a signed JWT for the given user.
     *
     * <p>The user's ID is stored as the JWT subject so we can look them up quickly
     * on every authenticated request without querying by email.
     *
     * @param user the authenticated user for whom to generate a token
     * @return a compact, URL-safe JWT string
     */
    public String generateToken(User user) {
        return Jwts.builder()
                .subject(user.getId().toString())         // Who this token belongs to
                .claim("rid", user.getRole().ordinal())     // Embedded role for future role-based access
                .claim("email", user.getEmail())          // Convenience claim for the frontend
                .claim(VERSION_CLAIM, user.getTokenVersion() == null ? 0 : user.getTokenVersion())
                .issuedAt(new Date())                     // When it was created
                .expiration(new Date(System.currentTimeMillis() + expirationMs)) // When it expires
                .signWith(getSigningKey())                // Sign with HMAC-SHA256
                .compact();                              // Produce the compact JWT string
    }

    /**
     * Extracts the user ID from a JWT's subject field.
     *
     * <p>Called by {@link JwtAuthFilter} to look up the user after validating the token.
     *
     * @param token a valid, signed JWT string
     * @return the user ID as a String (parse to Long before database lookup)
     */
    public String extractUserId(String token) {
        return Jwts.parser()
                .verifyWith(getSigningKey()) // Use the same key to verify the signature
                .build()
                .parseSignedClaims(token)   // Throws JwtException if invalid or expired
                .getPayload()
                .getSubject();              // Returns the user ID stored in the "sub" claim
    }

    /**
     * Validates a JWT by attempting to parse it with the signing key.
     *
     * <p>Returns {@code false} (rather than throwing) so the caller can
     * silently reject bad tokens without crashing.
     *
     * @param token the JWT string to validate
     * @return {@code true} if the token is syntactically valid and not expired;
     *         {@code false} otherwise
     */
    public boolean isTokenValid(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        try {
            Jwts.parser()
                    .verifyWith(getSigningKey())
                    .build()
                    .parseSignedClaims(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            // Covers expired, malformed, tampered, unsigned or wrongly-signed tokens
            return false;
        }
    }

    /**
     * Returns the token expiration time in milliseconds.
     * Used by {@link com.mailengine.mailengine.dto.response.AuthResponse} so the
     * frontend knows when to refresh the token.
     *
     * @return expiration time in milliseconds
     */
    public long getExpirationTime() {
        return expirationMs;
    }

    /**
     * Derives an HMAC-SHA256 {@link SecretKey} from the base64-encoded secret.
     *
     * @return the signing key for JWT generation and verification
     */
    private SecretKey getSigningKey() {
        byte[] keyBytes = Decoders.BASE64.decode(secretKey);
        return Keys.hmacShaKeyFor(keyBytes);
    }
}
