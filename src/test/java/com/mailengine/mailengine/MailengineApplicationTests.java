package com.mailengine.mailengine;

import com.mailengine.mailengine.integration.PostgresIntegrationSupport;
import org.junit.jupiter.api.Test;

/**
 * The whole application context starts against a real PostgreSQL (Testcontainers) with every migration
 * applied. Runs under {@code ./gradlew integrationTest}; needs Docker, not a local {@code .env}.
 */
class MailengineApplicationTests extends PostgresIntegrationSupport {

    @Test
    void contextLoads() {
    }

}
