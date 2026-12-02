package com.mailengine.mailengine.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * One-time tokens (password reset, email verification) are stored as their SHA-256, never as sent:
 * someone who can read the database cannot use what they find there. The tokens are long random
 * values, so a plain (unsalted) hash is enough to look them up by.
 */
public final class TokenHashing {

    private TokenHashing() {
    }

    public static String sha256Hex(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
