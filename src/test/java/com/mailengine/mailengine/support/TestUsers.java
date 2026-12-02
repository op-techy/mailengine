package com.mailengine.mailengine.support;

import com.mailengine.mailengine.entity.User;
import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.security.JwtService;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Shared fixtures for auth tests: users of each role and JwtService instances
 * wired with a known test secret.
 */
public final class TestUsers {

    /** Base64 of a 47-byte key: long enough for HMAC-SHA256. */
    public static final String SECRET =
            "dGVzdC1zZWNyZXQta2V5LWZvci1tYWlsZW5naW5lLXRlc3RzLTEyMzQ1Njc4OTA=";

    /** A different, equally valid key, for "signed by someone else" cases. */
    public static final String OTHER_SECRET =
            "YW5vdGhlci1zZWNyZXQta2V5LXRoYXQtaXMtbm90LXRoZS1zZXJ2ZXJzLWtleSE=";

    public static final long EXPIRATION_MS = 3_600_000L;

    private TestUsers() {
    }

    public static User user(long id, Role role) {
        User u = new User();
        u.setId(id);
        u.setName(role.name() + "-" + id);
        u.setEmail(role.name() + id + "@example.com");
        u.setPasswordHash("$2a$10$hash");
        u.setRole(role);
        u.setEmailVerified(true);
        u.setMustChangePwd(false);
        u.setFailedLoginAttempts(0);
        return u;
    }

    public static JwtService jwtService() {
        return jwtService(SECRET, EXPIRATION_MS);
    }

    public static JwtService jwtService(String secret, long expirationMs) {
        JwtService service = new JwtService();
        ReflectionTestUtils.setField(service, "secretKey", secret);
        ReflectionTestUtils.setField(service, "expirationMs", expirationMs);
        return service;
    }
}
