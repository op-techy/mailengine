package com.mailengine.mailengine.util;

import java.security.SecureRandom;
import java.time.Duration;

/** Temporary passwords for invites and admin resets: how they are made and how long they last. */
public final class TemporaryPasswords {

    /** An invited user may not see the email for a few days. */
    public static final Duration INVITE_VALIDITY = Duration.ofDays(7);
    /** A reset is asked for by someone who is waiting to log in. */
    public static final Duration ADMIN_RESET_VALIDITY = Duration.ofHours(24);

    static final int LENGTH = 16;
    /** Letters and digits without the ones that are easy to misread (0/O, 1/l/I): 57 symbols, about 93 bits. */
    static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    private static final SecureRandom RANDOM = new SecureRandom();

    private TemporaryPasswords() {
    }

    public static String generate() {
        StringBuilder password = new StringBuilder(LENGTH);
        for (int i = 0; i < LENGTH; i++) {
            password.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return password.toString();
    }

    /** "7 days", "24 hours": for the emails that carry the password. */
    public static String describe(Duration validity) {
        long hours = validity.toHours();
        return hours >= 48 && hours % 24 == 0 ? hours / 24 + " days" : hours + (hours == 1 ? " hour" : " hours");
    }
}
