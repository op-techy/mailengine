package com.mailengine.mailengine.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class SmtpEmailSender implements EmailSender {

    private final JavaMailSender javaMailSender;

    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent) {
        try {
            MimeMessage message = javaMailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setTo(toEmail);
            helper.setSubject(subject);
            helper.setText(htmlContent, true);
            helper.setFrom(fromName + " <" + fromEmail + ">");
            javaMailSender.send(message);
            String messageId = "smtp-" + UUID.randomUUID();
            log.info("SMTP sent email to {}: {}", toEmail, subject);
            return messageId;
        } catch (MessagingException e) {
            log.error("SMTP failed to send to {}: {}", toEmail, e.getMessage());
            return null;
        }
    }
}