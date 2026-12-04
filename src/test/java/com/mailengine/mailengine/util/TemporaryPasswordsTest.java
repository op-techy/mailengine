package com.mailengine.mailengine.util;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TemporaryPasswordsTest {

    @Test
    void passwordsAreSixteenUnambiguousCharacters() {
        for (int i = 0; i < 200; i++) {
            String password = TemporaryPasswords.generate();
            assertThat(password).hasSize(16).doesNotContainAnyWhitespaces();
            assertThat(password.chars()).allMatch(c -> TemporaryPasswords.ALPHABET.indexOf(c) >= 0);
        }
        assertThat(TemporaryPasswords.ALPHABET).doesNotContain("0", "O", "1", "l", "I");
    }

    @Test
    void passwordsDoNotRepeat() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            assertThat(seen.add(TemporaryPasswords.generate())).isTrue();
        }
    }

    @Test
    void validityIsDescribedForTheEmails() {
        assertThat(TemporaryPasswords.describe(TemporaryPasswords.INVITE_VALIDITY)).isEqualTo("7 days");
        assertThat(TemporaryPasswords.describe(TemporaryPasswords.ADMIN_RESET_VALIDITY)).isEqualTo("24 hours");
        assertThat(TemporaryPasswords.describe(Duration.ofHours(1))).isEqualTo("1 hour");
    }
}
