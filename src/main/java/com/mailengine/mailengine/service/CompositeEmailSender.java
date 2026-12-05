package com.mailengine.mailengine.service;

import java.util.Map;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * The primary email sender outside the mock-email profile (there, {@link MockEmailSender} is primary instead).
 * Tries Resend first (the most reliable on Railway), then SES if it was healthy at startup, then SMTP.
 */
@Slf4j
@Component
@Primary
@Profile("!mock-email")
@RequiredArgsConstructor
public class CompositeEmailSender implements EmailSender {

    private final ResendEmailSender resendEmailSender;
    private final SesEmailSender sesEmailSender;
    private final SmtpEmailSender smtpEmailSender;

    private boolean sesHealthy = false;

    @PostConstruct
    public void init() {
        sesHealthy = sesEmailSender.isHealthy();
        log.info("CompositeEmailSender initialized — SES healthy: {}", sesHealthy);
    }

    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent, Map<String, String> headers) {

        String messageId = resendEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent, headers);
        if (messageId != null) {
            return messageId;
        }

        if (sesHealthy) {
            messageId = sesEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent, headers);
            if (messageId != null) {
                return messageId;
            }
            log.warn("SES send failed for {}, falling back to SMTP", toEmail);
        }

        return smtpEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent, headers);
    }
}