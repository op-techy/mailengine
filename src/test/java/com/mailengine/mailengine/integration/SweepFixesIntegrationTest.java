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
    void templatesAndListsInUseAreRefusedWithAClearReason() throws Exception {
        long template = jdbc.queryForObject("insert into templates (name, html_content) values ('Used', '<p/>') returning id", Long.class);
        long list = jdbc.queryForObject("insert into recipient_lists (name) values ('Used') returning id", Long.class);
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, template_id) "
                + "values ('User', 'S', 'F', 'f@example.test', ?) returning id", Long.class, template);
        jdbc.update("insert into campaign_recipient_lists (campaign_id, recipient_list_id) values (?, ?)", campaign, list);

        mvc.perform(delete("/api/templates/{id}", template).with(authentication(ADMIN)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("used by 1 campaign")));
        mvc.perform(delete("/api/recipient-lists/{id}", list).with(authentication(ADMIN)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("used by 1 campaign")));
        assertThat(jdbc.queryForObject("select count(*) from templates where id = ?", Integer.class, template)).isOne();
        assertThat(jdbc.queryForObject("select count(*) from recipient_lists where id = ?", Integer.class, list)).isOne();
    }

    @Test
    void aListWithUploadsCanBeDeleted() throws Exception {
        long list = jdbc.queryForObject("insert into recipient_lists (name) values ('Uploaded to') returning id", Long.class);
        long upload = jdbc.queryForObject("insert into file_uploads (recipient_list_id, file_name, status) "
                + "values (?, 'odd.csv', 'failed') returning id", Long.class, list);
        jdbc.update("insert into pending_upload_files (upload_id, file_name, content) values (?, 'odd.csv', '\\x00')", upload);

        mvc.perform(delete("/api/recipient-lists/{id}", list).with(authentication(ADMIN))).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("select count(*) from file_uploads where id = ?", Integer.class, upload)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from pending_upload_files where upload_id = ?", Integer.class, upload)).isZero();
    }

    @Test
    void clicksOnlyRedirectToLinksInThatEmail() throws Exception {
        String token = java.util.UUID.randomUUID().toString();
        String sent = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("https://shop.example.test/sale".getBytes(StandardCharsets.UTF_8));
        String other = java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString("https://phish.example.test/login".getBytes(StandardCharsets.UTF_8));
        jdbc.update("insert into email_queue (to_email, html_content, subject_line, from_name, from_email, click_token, status) "
                + "values ('c@example.test', ?, 'S', 'F', 'f@example.test', ?, 'sent')",
                "<a href=\"http://localhost/track/click/" + token + "?t=" + sent + "\">Sale</a>", token);

        mvc.perform(get("/track/click/{t}", token).param("t", sent))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://shop.example.test/sale"));
        mvc.perform(get("/track/click/{t}", token).param("t", other)).andExpect(status().isNotFound());
        mvc.perform(get("/track/click/{t}", token)).andExpect(status().isNotFound());
        mvc.perform(get("/track/click/{t}", "no-such-token").param("t", other)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("select count(*) from tracking_events where link_url like 'https://phish%'", Integer.class))
                .as("no fake clicks recorded").isZero();
    }

    @Test
    void analyticsAnswersAreCached() throws Exception {
        long campaign = jdbc.queryForObject("insert into campaigns (name, subject_line, from_name, from_email, status, total_sent) "
                + "values ('Cached', 'S', 'F', 'f@example.test', 'sent', 10) returning id", Long.class);
        String first = mvc.perform(get("/api/analytics/campaigns/{id}/overview", campaign).with(authentication(ADMIN)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

        jdbc.update("insert into tracking_events (campaign_id, event_type) values (?, 'open')", campaign);

        mvc.perform(get("/api/analytics/campaigns/{id}/overview", campaign).with(authentication(ADMIN)))
                .andExpect(status().isOk())
                .andExpect(content().json(first, org.springframework.test.json.JsonCompareMode.STRICT));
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
