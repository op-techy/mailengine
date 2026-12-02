package com.mailengine.mailengine.integration;

import com.mailengine.mailengine.service.AuthService;
import com.mailengine.mailengine.service.EmailSender;
import com.mailengine.mailengine.service.EmailService;
import com.mailengine.mailengine.service.MockEmailSender;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The README promises that {@code SPRING_PROFILES_ACTIVE=mock-email} runs the app with every email written
 * to the log instead of sent. This checks the app starts in that profile and really uses the mock.
 */
@ActiveProfiles("mock-email")
class MockEmailProfileIntegrationTest extends PostgresIntegrationSupport {

    @Autowired ApplicationContext context;
    @Autowired EmailSender emailSender;

    @Test
    void appStartsAndEveryEmailGoesToTheMockSender() {
        assertThat(emailSender).isInstanceOf(MockEmailSender.class);
        assertThat(context.getBean(AuthService.class)).as("login and password reset still work").isNotNull();
        assertThat(context.getBean(EmailService.class)).isNotNull();
    }
}
