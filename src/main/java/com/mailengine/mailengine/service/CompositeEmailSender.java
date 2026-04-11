package com.mailengine.mailengine.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * The primary {@link EmailSender} implementation that tries AWS SES first,
 * then falls back to SMTP if SES is unavailable or unhealthy.
 *
 * <p>Think of this as an intelligent postal worker who tries the fastest courier
 * (SES) and switches to a slower but reliable backup (SMTP) if the first fails.
 *
 * <p>{@code @Primary} tells Spring to inject this bean wherever an
 * {@link EmailSender} is needed, even though multiple implementations exist.
 *
 * <p>Health check:
 * At startup ({@code @PostConstruct}), this class calls
 * {@link SesEmailSender#isHealthy()} which makes a lightweight
 * {@code getSendQuota} call to SES. If that succeeds, SES is marked healthy
 * and used for all sends. If not, SMTP is used exclusively.
 */
@Slf4j
@Component
@Primary
@RequiredArgsConstructor
public class CompositeEmailSender implements EmailSender {

    private final SesEmailSender sesEmailSender;
    private final SmtpEmailSender smtpEmailSender;

    /** Set to true at startup if SES credentials and permissions are valid. */
    private boolean sesHealthy = false;

    /**
     * Performs a health check on SES at application startup.
     * This runs once after Spring has injected all dependencies.
     */
    @PostConstruct
    public void init() {
        sesHealthy = sesEmailSender.isHealthy();
        log.info("CompositeEmailSender initialized — SES healthy: {}", sesHealthy);
    }

    /**
     * Sends an email via SES if healthy, falling back to SMTP on failure.
     *
     * @param toEmail     recipient address
     * @param fromName    sender display name
     * @param fromEmail   sender address (must be SES-verified)
     * @param subject     email subject
     * @param htmlContent personalised HTML body
     * @return message ID from whichever provider accepted the email, or {@code null}
     */
    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent) {
        if (sesHealthy) {
            // Try SES first — it is faster, more scalable, and cheaper at volume
            String messageId = sesEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent);
            if (messageId != null) {
                return messageId;
            }
            // SES failed on this individual send — fall through to SMTP
            log.warn("SES send failed for {}, falling back to SMTP", toEmail);
        }
        // Use SMTP as the fallback
        return smtpEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent);
    }
}
