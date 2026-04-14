package com.mailengine.mailengine.service;

import com.resend.Resend;
import com.resend.core.exception.ResendException;
import com.resend.services.emails.model.CreateEmailOptions;
import com.resend.services.emails.model.CreateEmailResponse;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ResendEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(ResendEmailSender.class);

    @Value("${RESEND_API_KEY}")
    private String apiKey;

    private Resend resend;

    @PostConstruct
    public void init() {
        this.resend = new Resend(apiKey);
        log.info("ResendEmailSender initialized with API key");
    }

    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent) {
        try {
            String from = String.format("%s <%s>", fromName, fromEmail);

            CreateEmailOptions options = CreateEmailOptions.builder()
                    .from(from)
                    .to(toEmail)
                    .subject(subject)
                    .html(htmlContent)
                    .build();

            CreateEmailResponse response = resend.emails().send(options);
            log.info("Email sent successfully via Resend API to {}: Resend ID {}",
                    toEmail, response.getId());
            return response.getId();
        } catch (ResendException e) {
            log.error("Failed to send email via Resend API to {}: {}", toEmail, e.getMessage());
            return null;
        }
    }
}