package com.mailengine.mailengine;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Entry point for the MailEngine application.
 *
 * <p>MailEngine is an email marketing platform (similar to Mailchimp) that allows
 * companies to create email templates, manage recipient lists, send bulk campaigns
 * via AWS SES or SMTP (Brevo/Gmail), and track opens, clicks, and engagement.
 *
 * <p>Key annotations:
 * <ul>
 *   <li>{@code @SpringBootApplication} — triggers component scan, auto-configuration,
 *       and marks this as the root application class.</li>
 *   <li>{@code @EnableAsync} — allows methods annotated with {@code @Async} to run
 *       in a background thread pool. Used by {@code FileUploadService} and
 *       {@code EmailService} to avoid blocking HTTP request threads.</li>
 *   <li>{@code @EnableScheduling} — activates the {@code @Scheduled} annotation so
 *       the {@code EmailSenderWorker} polling loop and the nightly
 *       {@code EngagementScoreService} job run automatically.</li>
 * </ul>
 */
@SpringBootApplication
@EnableAsync
@EnableScheduling
public class MailengineApplication {

    /**
     * Application entry point. Delegates to Spring Boot's auto-configuration
     * and context initialization.
     *
     * @param args command-line arguments (not used)
     */
    public static void main(String[] args) {
        SpringApplication.run(MailengineApplication.class, args);
    }
}
