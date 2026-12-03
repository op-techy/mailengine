package com.mailengine.mailengine.integration;

import com.mailengine.mailengine.service.EmailSender;
import com.mailengine.mailengine.service.MockEmailSender;
import com.mailengine.mailengine.support.TestUsers;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/**
 * The app starts with only the required settings (database, JWT, APP_BASE_URL, AWS_FROM_EMAIL) in the
 * mock-email profile: no Resend, SMTP, AWS or S3 credentials and no GeoIP database.
 *
 * <p>Not a {@link PostgresIntegrationSupport} subclass, because that one fills every credential with a fake.
 * The optional settings are set blank here, not left out, so a local {@code .env} can't fill them in.
 */
@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("mock-email")
class MinimalConfigIntegrationTest {

    private static final List<String> OPTIONAL = List.of(
            "RESEND_API_KEY", "MAIL_HOST", "MAIL_USERNAME", "MAIL_PASSWORD",
            "aws.access-key-id", "aws.secret-access-key", "aws.s3.bucket", "app.geoip.database-path");

    @DynamicPropertySource
    static void requiredSettingsOnly(DynamicPropertyRegistry r) {
        var postgres = PostgresIntegrationSupport.POSTGRES;
        r.add("spring.datasource.url", postgres::getJdbcUrl);
        r.add("spring.datasource.username", postgres::getUsername);
        r.add("spring.datasource.password", postgres::getPassword);
        r.add("jwt.secret", () -> TestUsers.SECRET);
        r.add("jwt.expiration", () -> "3600000");
        r.add("app.base-url", () -> "http://localhost:8080");
        r.add("aws.from-email", () -> "noreply@example.test");
        r.add("app.sending.delay-ms", () -> "3600000");
        r.add("app.scheduling.check-ms", () -> "3600000");
        OPTIONAL.forEach(key -> r.add(key, () -> ""));
    }

    @Autowired Environment environment;
    @Autowired EmailSender emailSender;
    @Autowired MockMvc mvc;

    @Test
    void appStartsWithoutAnyOptionalCredentials() {
        OPTIONAL.forEach(key -> assertThat(environment.getProperty(key)).as(key).isEmpty());
        assertThat(emailSender).isInstanceOf(MockEmailSender.class);
    }

    @Test
    void imageUploadWithoutABucketSaysItIsNotConfigured() throws Exception {
        var image = new MockMultipartFile("file", "logo.png", "image/png", new byte[]{1, 2, 3});

        var response = mvc.perform(multipart("/api/upload/image").file(image)
                        .with(authentication(PostgresIntegrationSupport.ADMIN)))
                .andReturn().getResponse();

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getContentAsString()).contains("AWS_S3_BUCKET");
    }
}
