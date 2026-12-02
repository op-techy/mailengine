package com.mailengine.mailengine.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * A no-op {@link EmailSender} implementation for local development and testing.
 *
 * <p>Active only when the Spring profile {@code mock-email} is set in the
 * {@code .env} file: {@code SPRING_PROFILES_ACTIVE=mock-email}.
 *
 * <p>Instead of sending real emails, it logs the email details to the console.
 * This is useful when you want to test the full send pipeline (queue, worker,
 * tracking) without needing real AWS credentials or a real inbox.
 *
 * <p>When this profile is active, {@code CompositeEmailSender} is NOT used —
 * Spring injects this bean directly instead because {@code @Primary
@Profile("mock-email")}
 * excludes the SES and SMTP senders from the context.
 */
@Slf4j
@Service
@Primary
@Profile("mock-email")
public class MockEmailSender implements EmailSender {

    /**
     * Logs email details to the console and returns a fake message ID.
     *
     * @return a fake message ID prefixed with "mock-" so you can distinguish
     *         it from real SES/SMTP message IDs in the database
     */
    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent) {
        log.info("========== MOCK EMAIL SENT ==========");
        log.info("To: {}", toEmail);
        log.info("From: {} <{}>", fromName, fromEmail);
        log.info("Subject: {}", subject);
        log.info("HTML Length: {} characters", htmlContent.length());
        // Log only the first 200 characters to avoid flooding the log
        String snippet = htmlContent.length() > 200
                ? htmlContent.substring(0, 200) + "..."
                : htmlContent;
        log.info("HTML Snippet: {}", snippet);
        log.info("======================================");
        // Return a unique fake message ID so the worker can store it on the queue row
        return "mock-" + UUID.randomUUID();
    }
}
