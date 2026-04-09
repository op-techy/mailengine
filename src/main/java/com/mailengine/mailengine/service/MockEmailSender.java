package com.mailengine.mailengine.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Slf4j
@Service
@Profile("mock-email")
public class MockEmailSender implements EmailSender {

    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent) {
        log.info("========== MOCK EMAIL SENT ==========");
        log.info("To: {}", toEmail);
        log.info("From: {} <{}>", fromName, fromEmail);
        log.info("Subject: {}", subject);
        log.info("HTML Length: {} characters", htmlContent.length());
        String snippet = htmlContent.length() > 200 ? htmlContent.substring(0, 200) + "..." : htmlContent;
        log.info("HTML Snippet: {}", snippet);
        log.info("======================================");
        return "mock-" + UUID.randomUUID();
    }
}