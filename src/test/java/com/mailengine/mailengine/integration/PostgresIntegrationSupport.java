package com.mailengine.mailengine.integration;

import com.mailengine.mailengine.entity.enums.Role;
import com.mailengine.mailengine.support.TestUsers;
import org.junit.jupiter.api.Tag;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * Whole application against a real PostgreSQL 16 in Docker, schema built by the real Flyway migrations.
 *
 * <p>Every external service gets a fake setting, so nothing from a local {@code .env} (real AWS, Resend or
 * SMTP credentials) is ever used. The schedulers are slowed to once an hour so tests drive the email worker
 * and the campaign dispatcher themselves, step by step.
 */
@Tag("integration")
@SpringBootTest
@AutoConfigureMockMvc
public abstract class PostgresIntegrationSupport {

    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        POSTGRES.start();
        // Ryuk is disabled for these runs (see build.gradle), so stop the container when the JVM exits
        Runtime.getRuntime().addShutdownHook(new Thread(POSTGRES::stop, "stop-postgres"));
    }

    /** The admin seeded by V21 has id 1; requests made "as" this user pass every role check. */
    protected static final UsernamePasswordAuthenticationToken ADMIN;

    static {
        var admin = TestUsers.user(1L, Role.admin);
        ADMIN = new UsernamePasswordAuthenticationToken(admin, null, admin.getAuthorities());
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("jwt.secret", () -> TestUsers.SECRET);
        r.add("jwt.expiration", () -> "3600000");
        r.add("MAIL_HOST", () -> "localhost");
        r.add("MAIL_PORT", () -> "2525");
        r.add("MAIL_USERNAME", () -> "test");
        r.add("MAIL_PASSWORD", () -> "test");
        r.add("RESEND_API_KEY", () -> "re_test_dummy");
        r.add("aws.region", () -> "us-east-1");
        r.add("aws.access-key-id", () -> "test");
        r.add("aws.secret-access-key", () -> "test");
        r.add("aws.from-email", () -> "noreply@example.test");
        r.add("aws.s3.bucket", () -> "test-bucket");
        r.add("ipinfo.token", () -> "test");
        r.add("app.base-url", () -> "http://localhost:8080");
        // Tests run the worker and the dispatcher by hand; the schedulers would only race with them
        r.add("app.sending.delay-ms", () -> "3600000");
        r.add("app.scheduling.check-ms", () -> "3600000");
        r.add("logging.level.org.springframework", () -> "WARN");
        r.add("logging.level.org.hibernate", () -> "WARN");
        r.add("logging.level.com.mailengine", () -> "WARN");
    }
}
