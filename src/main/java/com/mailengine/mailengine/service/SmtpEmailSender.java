package com.mailengine.mailengine.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.io.UnsupportedEncodingException;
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

            // Set the display "From" address to whatever is passed (e.g., no.reply@mailengine.com)
            // while the actual SMTP authentication still uses the Gmail account.
            InternetAddress fromAddress = new InternetAddress();
            fromAddress.setAddress(fromEmail);
            fromAddress.setPersonal(fromName);
            helper.setFrom(fromAddress);

            // Optional: Set Reply-To to the same address
            helper.setReplyTo(fromEmail);

            javaMailSender.send(message);
            String messageId = "smtp-" + UUID.randomUUID();
            log.info("SMTP sent email to {}: {}", toEmail, subject);
            return messageId;
        } catch (MessagingException | UnsupportedEncodingException e) {
            log.error("SMTP failed to send to {}: {}", toEmail, e.getMessage());
            return null;
        }
    }
}