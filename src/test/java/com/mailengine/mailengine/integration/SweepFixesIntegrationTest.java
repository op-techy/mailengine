package com.mailengine.mailengine.integration;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Regressions found by the end-to-end sweep, checked through the real API against Postgres. */
class SweepFixesIntegrationTest extends PostgresIntegrationSupport {

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;

    @Test
    void deletingAUserKeepsTheirTemplatesAndCampaigns() throws Exception {
        long user = jdbc.queryForObject("insert into users (name, email, password_hash, role) "
                + "values ('Leaver', 'leaver@example.test', 'x', 'editor') returning id", Long.class);
        long invited = jdbc.queryForObject("insert into users (name, email, password_hash, role, invited_by) "
                + "values ('Invitee', 'invitee@example.test', 'x', 'viewer', ?) returning id", Long.class, user);
        long template = jdbc.queryForObject("insert into templates (name, html_content, created_by) "
                + "values ('Kept', '<p>hi</p>', ?) returning id", Long.class, user);
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, created_by) "
                + "values ('Kept', 'S', 'F', 'f@example.test', ?) returning id", Long.class, user);

        mvc.perform(delete("/api/users/{id}", user).with(authentication(ADMIN))).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("select created_by from templates where id = ?", Long.class, template)).isNull();
        assertThat(jdbc.queryForObject("select created_by from campaigns where id = ?", Long.class, campaign)).isNull();
        assertThat(jdbc.queryForObject("select invited_by from users where id = ?", Long.class, invited)).isNull();
        mvc.perform(get("/api/templates/{id}", template).with(authentication(ADMIN))).andExpect(status().isOk());
        mvc.perform(get("/api/campaigns/{id}", campaign).with(authentication(ADMIN))).andExpect(status().isOk());
    }

    @Test
    void onlyHtmlFilesAreAcceptedAsTemplates() throws Exception {
        mvc.perform(multipart("/api/templates/upload-html")
                        .file(new MockMultipartFile("file", "welcome.HTML", "text/html",
                                "<h1>Héllo</h1>".getBytes(StandardCharsets.UTF_8))).with(authentication(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.htmlContent").value("<h1>Héllo</h1>"));
        mvc.perform(multipart("/api/templates/upload-html")
                        .file(new MockMultipartFile("file", "photo.png", "image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G'})).with(authentication(ADMIN)))
                .andExpect(status().isBadRequest());
        mvc.perform(multipart("/api/templates/upload-html")
                        .file(new MockMultipartFile("file", "fake.html", "text/html", new byte[]{'<', 0, 0, 1})).with(authentication(ADMIN)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void testSendNeedsValidAddresses() throws Exception {
        for (String body : new String[]{"{}", "{\"testEmails\": []}", "{\"testEmails\": [\"not-an-email\"]}",
                "{\"testEmails\": [\"\"]}"}) {
            mvc.perform(post("/api/campaigns/{id}/test", 1).with(authentication(ADMIN))
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest());
        }
    }
}
