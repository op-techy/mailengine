package com.mailengine.mailengine.config;

import com.mailengine.mailengine.security.SecurityConfig;
import com.mailengine.mailengine.service.GeoIpService;
import com.mailengine.mailengine.service.ResendEmailSender;
import com.mailengine.mailengine.service.SmtpEmailSender;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.cors.CorsConfiguration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.any;

/** Settings that may be left unset: the app starts and the feature is skipped instead of failing. */
class OptionalSettingsTest {

    @Test
    void resendWithoutApiKeyIsSkipped() {
        ResendEmailSender sender = new ResendEmailSender();
        ReflectionTestUtils.setField(sender, "apiKey", "");
        sender.init();

        assertThat(sender.send("to@example.test", "Team", "team@example.test", "Hi", "<p>Hi</p>"))
                .as("null lets CompositeEmailSender fall back to the next sender").isNull();
    }

    @Test
    void smtpWithoutUsernameIsSkippedWithoutConnecting() {
        JavaMailSenderImpl mail = spy(new JavaMailSenderImpl());
        mail.setHost("smtp.invalid");
        SmtpEmailSender sender = new SmtpEmailSender(mail);

        assertThat(sender.send("to@example.test", "Team", "team@example.test", "Hi", "<p>Hi</p>")).isNull();
        verify(mail, never()).send(any(jakarta.mail.internet.MimeMessage.class));
    }

    @Test
    void geoLookupWithoutAUsableDatabaseReturnsNothing() throws Exception {
        java.nio.file.Path junk = java.nio.file.Files.createTempFile("geo", ".mmdb");
        java.nio.file.Files.writeString(junk, "not a maxmind database");
        try {
            assertThat(new GeoIpService("").lookup("8.8.8.8")).as("not configured").isNull();
            assertThat(new GeoIpService("/nowhere/GeoLite2-City.mmdb").lookup("8.8.8.8")).as("missing file").isNull();
            assertThat(new GeoIpService(junk.toString()).lookup("8.8.8.8")).as("unreadable file").isNull();
        } finally {
            java.nio.file.Files.delete(junk);
        }
    }

    @Test
    void corsAllowsTheConfiguredOriginsAndNeverCredentials() {
        CorsConfiguration cors = cors(List.of("https://app.example.com", " https://admin.example.com "));

        assertThat(cors.checkOrigin("https://app.example.com")).isEqualTo("https://app.example.com");
        assertThat(cors.checkOrigin("https://admin.example.com")).as("spaces around entries are ignored")
                .isEqualTo("https://admin.example.com");
        assertThat(cors.checkOrigin("https://evil.example.com")).isNull();
        assertThat(cors.getAllowCredentials()).isFalse();
    }

    @Test
    void corsDefaultAllowsAnyOrigin() {
        assertThat(cors(List.of("*")).checkOrigin("https://anything.example.com")).isEqualTo("*");
    }

    private static CorsConfiguration cors(List<String> origins) {
        SecurityConfig config = new SecurityConfig(mock(com.mailengine.mailengine.security.JwtAuthFilter.class));
        ReflectionTestUtils.setField(config, "allowedOrigins", origins);
        return config.corsConfigurationSource().getCorsConfiguration(new MockHttpServletRequest("GET", "/api/campaigns"));
    }
}
