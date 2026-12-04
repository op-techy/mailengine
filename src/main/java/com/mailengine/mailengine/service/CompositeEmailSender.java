package com.mailengine.mailengine.service;

import java.util.Map;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Primary
@Profile("!mock-email")   // in mock-email, MockEmailSender is the primary sender instead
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

        // 1. Try Resend API first (most reliable on Railway)
        String messageId = resendEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent, headers);
        if (messageId != null) {
            return messageId;
        }

        // 2. Fallback to SES if healthy
        if (sesHealthy) {
            messageId = sesEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent, headers);
            if (messageId != null) {
                return messageId;
            }
            log.warn("SES send failed for {}, falling back to SMTP", toEmail);
        }

        // 3. Final fallback to SMTP
        return smtpEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent, headers);
    }
}