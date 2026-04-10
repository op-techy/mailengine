package com.mailengine.mailengine.service;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@Primary   // <-- This tells Spring to inject this bean when there are multiple EmailSender candidates
@RequiredArgsConstructor
public class CompositeEmailSender implements EmailSender {

    private final SesEmailSender sesEmailSender;
    private final SmtpEmailSender smtpEmailSender;

    private boolean sesHealthy = false;

    @PostConstruct
    public void init() {
        sesHealthy = sesEmailSender.isHealthy();
        log.info("CompositeEmailSender initialized - SES healthy: {}", sesHealthy);
    }

    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent) {
        if (sesHealthy) {
            String messageId = sesEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent);
            if (messageId != null) {
                return messageId;
            }
            log.warn("SES send failed, falling back to SMTP");
        }
        return smtpEmailSender.send(toEmail, fromName, fromEmail, subject, htmlContent);
    }
}