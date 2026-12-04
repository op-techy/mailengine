package com.mailengine.mailengine.security;

import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.support.TestUsers;
import io.jsonwebtoken.JwtException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private final JwtService jwtService = TestUsers.jwtService();
    private final User admin = TestUsers.user(42L, Role.admin);

    @Test
    void generatedTokenIsValidAndCarriesUserIdAsSubject() {
        String token = jwtService.generateToken(admin);

        assertThat(jwtService.isTokenValid(token)).isTrue();
        assertThat(jwtService.extractUserId(token)).isEqualTo("42");
    }

    @Test
    void tokenCarriesTheUsersTokenVersion() {
        admin.setTokenVersion(3);

        JwtService.TokenClaims claims = jwtService.parse(jwtService.generateToken(admin));

        assertThat(claims.userId()).isEqualTo(42L);
        assertThat(claims.tokenVersion()).isEqualTo(3);
    }

    @Test
    void tokenIssuedBeforeVersionsExistedCountsAsVersionZero() {
        String legacy = io.jsonwebtoken.Jwts.builder().subject("42")
                .expiration(new java.util.Date(System.currentTimeMillis() + 60_000))
                .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
                        io.jsonwebtoken.io.Decoders.BASE64.decode(TestUsers.SECRET)))
                .compact();

        assertThat(jwtService.parse(legacy).tokenVersion()).isZero();
    }

    @Test
    void expiredTokenIsRejected() {
        JwtService expiring = TestUsers.jwtService(TestUsers.SECRET, -1_000L);
        String token = expiring.generateToken(admin);

        assertThat(jwtService.isTokenValid(token)).isFalse();
        assertThatThrownBy(() -> jwtService.extractUserId(token)).isInstanceOf(JwtException.class);
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() {
        String foreign = TestUsers.jwtService(TestUsers.OTHER_SECRET, TestUsers.EXPIRATION_MS)
                .generateToken(admin);

        assertThat(jwtService.isTokenValid(foreign)).isFalse();
    }

    @Test
    void tokenWithTamperedPayloadIsRejected() {
        String[] parts = jwtService.generateToken(TestUsers.user(7L, Role.viewer)).split("\\.");
        String forgedPayload = base64Url("{\"sub\":\"1\",\"rid\":0,\"exp\":9999999999}");
        String forged = parts[0] + "." + forgedPayload + "." + parts[2];

        assertThat(jwtService.isTokenValid(forged)).isFalse();
    }

    @Test
    void unsignedAlgNoneTokenIsRejected() {
        String unsigned = base64Url("{\"alg\":\"none\"}") + "."
                + base64Url("{\"sub\":\"1\",\"exp\":9999999999}") + ".";

        assertThat(jwtService.isTokenValid(unsigned)).isFalse();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "garbage", "a.b.c", "Bearer x", "eyJhbGciOiJIUzI1NiJ9..."})
    void malformedOrMissingTokensAreInvalidRatherThanThrowing(String token) {
        assertThat(jwtService.isTokenValid(token)).isFalse();
    }

    private static String base64Url(String json) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }
}
