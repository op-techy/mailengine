package com.mailengine.mailengine.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailengine.mailengine.security.TokenHashing;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;

import java.sql.Timestamp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Login against the real migrations and a real transaction manager, which mocked repositories can't show, and
 * changing or resetting a password, which signs the user out everywhere.
 */
class AuthIntegrationTest extends PostgresIntegrationSupport {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder passwordEncoder;
    @Autowired ObjectMapper objectMapper;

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

    /** Once the account is locked, even the right password is refused. */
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

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, "Right-pass-1")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.message").value("Account locked, try again later"));
    }

    @Test
    void changingThePasswordRevokesEveryEarlierTokenAndReturnsAWorkingOne() throws Exception {
        String email = editor("change");
        String laptop = login(email, "Right-pass-1");
        String phone = login(email, "Right-pass-1");

        String body = mvc.perform(post("/api/auth/change-password").header("Authorization", "Bearer " + laptop)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"Right-pass-1\",\"newPassword\":\"New-pass-22\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Password changed"))
                .andReturn().getResponse().getContentAsString();
        String fresh = objectMapper.readTree(body).get("token").asText();

        assertThat(statusWith(laptop)).as("the token used for the change").isEqualTo(401);
        assertThat(statusWith(phone)).as("another session").isEqualTo(401);
        assertThat(statusWith(fresh)).as("the token returned by the change").isEqualTo(200);
    }

    @Test
    void resettingThePasswordRevokesEveryEarlierToken() throws Exception {
        String email = editor("reset");
        String session = login(email, "Right-pass-1");
        Long userId = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
        jdbc.update("INSERT INTO password_reset_tokens (token, user_id, expires_at) VALUES (?, ?, NOW() + INTERVAL '1 hour')",
                TokenHashing.sha256Hex("reset-tok-" + email), userId);

        mvc.perform(post("/api/auth/reset-password").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"reset-tok-" + email + "\",\"newPassword\":\"New-pass-22\"}"))
                .andExpect(status().isOk());

        assertThat(statusWith(session)).isEqualTo(401);
        assertThat(statusWith(login(email, "New-pass-22"))).isEqualTo(200);
    }

    private String editor(String tag) {
        String email = tag + "-" + System.nanoTime() + "@example.test";
        jdbc.update("INSERT INTO users (name, email, password_hash, role, email_verified, must_change_pwd) "
                + "VALUES ('Ed', ?, ?, 'editor', true, false)", email, passwordEncoder.encode("Right-pass-1"));
        return email;
    }

    private String login(String email, String password) throws Exception {
        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content(loginBody(email, password)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body).get("token").asText();
    }

    private int statusWith(String token) throws Exception {
        return mvc.perform(get("/api/campaigns").header("Authorization", "Bearer " + token))
                .andReturn().getResponse().getStatus();
    }
}
