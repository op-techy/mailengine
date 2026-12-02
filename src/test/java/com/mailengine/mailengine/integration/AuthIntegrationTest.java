package com.mailengine.mailengine.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Login against the real migrations and a real transaction manager, which mocked repositories can't show. */
class AuthIntegrationTest extends PostgresIntegrationSupport {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwordEncoder;

    private String loginBody(String email, String password) {
        return "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}";
    }

    @Test
    void seededAdminLogsInWithTheDocumentedPassword() throws Exception {
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody("admin@mailengine.internal", "ChangeMe123!")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty())
                .andExpect(jsonPath("$.mustChangePassword").value(true));
    }

    @Test
    void wrongPasswordsAreCountedAndTheFifthLocksTheAccount() throws Exception {
        String email = "lockout@example.test";
        jdbc.update("INSERT INTO users (name, email, password_hash, role, email_verified, must_change_pwd) "
                + "VALUES ('Lockout', ?, ?, 'editor', true, false)", email, passwordEncoder.encode("Right-pass-1"));

        for (int i = 1; i <= 5; i++) {
            mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .content(loginBody(email, "wrong-pass")))
                    .andExpect(status().isUnauthorized());
        }

        Integer attempts = jdbc.queryForObject("SELECT failed_login_attempts FROM users WHERE email = ?", Integer.class, email);
        Timestamp lockedUntil = jdbc.queryForObject("SELECT locked_until FROM users WHERE email = ?", Timestamp.class, email);
        assertThat(attempts).isEqualTo(5);
        assertThat(lockedUntil).as("account is locked after 5 wrong passwords").isNotNull();

        // Even the right password is refused while locked
        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, "Right-pass-1")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Account locked, try again later"));
    }
}
