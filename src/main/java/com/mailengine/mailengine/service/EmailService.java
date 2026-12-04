package com.mailengine.mailengine.service;

import com.mailengine.mailengine.util.TemporaryPasswords;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

@Service
@Slf4j
public class EmailService {

    @Autowired
    private EmailSender emailSender;   // CompositeEmailSender will be injected

    @Value("${aws.from-email}")
    private String fromAddress;

    @Value("${app.base-url:http://localhost:8080}")
    private String baseUrl;

    @PostConstruct
    public void init() {
        log.info("EmailService initialized - EmailSender present: {}", emailSender != null);
        log.info("From address: {}", fromAddress);
    }

    @Async
    public void sendVerificationEmail(String toEmail, String token) {
        String link = baseUrl + "/verify-email?token=" + token;
        String body = "Welcome to MailEngine!\n\nPlease verify your email: " + link;
        send(toEmail, "Verify your MailEngine account", body);
    }

    @Async
    public void sendPasswordResetEmail(String toEmail, String token) {
        String link = baseUrl + "/reset-password?token=" + token;
        send(toEmail,
                "Reset your MailEngine password",
                "You requested a password reset.\n\nClick the link below to set a new password:\n\n"
                        + link + "\n\nThis link expires in 1 hour.\n\nIf you did not request this, please ignore this email.");
    }

    @Async
    public void sendInvitationEmail(String toEmail, String tempPassword, String inviterName) {
        send(toEmail,
                "You've been invited to MailEngine",
                "Hi,\n\n" + inviterName + " has invited you to join their MailEngine team.\n\n"
                        + "Your temporary credentials:\n"
                        + "  Email:    " + toEmail + "\n"
                        + "  Password: " + tempPassword + "\n\n"
                        + "Log in at: " + baseUrl + "/login\n\n"
                        + "This password expires in " + TemporaryPasswords.describe(TemporaryPasswords.INVITE_VALIDITY)
                        + ". You will be asked to change it on first login.");
    }

    @Async
    public void sendAdminPasswordResetEmail(String toEmail, String tempPassword) {
        send(toEmail,
                "Your MailEngine password has been reset",
                "An administrator has reset your password.\n\n"
                        + "Your temporary password: " + tempPassword + "\n\n"
                        + "Log in at: " + baseUrl + "/login\n\n"
                        + "This password expires in " + TemporaryPasswords.describe(TemporaryPasswords.ADMIN_RESET_VALIDITY)
                        + ". You will be asked to set a new password on login.");
    }

    private void send(String to, String subject, String body) {
        if (emailSender == null) {
            log.error("EmailSender is null! Cannot send email.");
            return;
        }
        String messageId = emailSender.send(to, "MailEngine", fromAddress, subject, body);
        if (messageId != null) {
            log.info("Transactional email sent to {}: {}", to, subject);
        } else {
            log.error("Failed to send transactional email to {}", to);
        }
    }
}