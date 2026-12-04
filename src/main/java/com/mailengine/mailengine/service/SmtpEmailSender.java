package com.mailengine.mailengine.service;

import java.util.Map;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import java.io.UnsupportedEncodingException;
import java.util.UUID;

/**
 * Sends emails via SMTP — used as a fallback when AWS SES is unavailable.
 *
 * <p>Configured via {@link com.mailengine.mailengine.config.MailConfig} which
 * reads SMTP credentials from environment variables ({@code MAIL_HOST},
 * {@code MAIL_PORT}, {@code MAIL_USERNAME}, {@code MAIL_PASSWORD}).
 *
 * <p>Compatible with any SMTP provider: Brevo (formerly Sendinblue), Gmail,
 * Mailgun, etc. Note that Gmail limits free accounts to 500 emails/day.
 * Brevo's free tier allows 300/day and is better suited for bulk sending.
 *
 * <p>This sender is used by {@link CompositeEmailSender} as a fallback only
 * when {@link SesEmailSender#isHealthy()} returns {@code false} or when a
 * specific SES send fails.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SmtpEmailSender implements EmailSender {

    private final JavaMailSender javaMailSender;

    private final java.util.concurrent.atomic.AtomicBoolean notConfiguredWarned =
            new java.util.concurrent.atomic.AtomicBoolean();

    /**
     * Sends a single HTML email via SMTP.
     *
     * <p>Sets the {@code From} display name to the passed {@code fromName}
     * and the {@code Reply-To} to {@code fromEmail}, while the actual SMTP
     * authentication still uses the configured SMTP account credentials.
     * This allows campaign emails to appear to come from the brand's email
     * address rather than the SMTP account.
     *
     * @param toEmail     recipient address
     * @param fromName    display name shown to the recipient
     * @param fromEmail   "From" and "Reply-To" address shown to the recipient
     * @param subject     email subject line
     * @param htmlContent fully personalised HTML body
     * @return a synthetic message ID prefixed with "smtp-"; {@code null} on failure
     */
    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent, Map<String, String> headers) {
        // MailConfig always turns SMTP auth on, so without MAIL_USERNAME there is no usable SMTP account
        if (javaMailSender instanceof JavaMailSenderImpl impl
                && (impl.getUsername() == null || impl.getUsername().isBlank())) {
            if (notConfiguredWarned.compareAndSet(false, true)) {
                log.warn("SMTP is not configured (MAIL_USERNAME unset): skipping SMTP sends");
            }
            return null;
        }
        try {
            MimeMessage message = javaMailSender.createMimeMessage();
            // true = multipart message; "UTF-8" = charset for all parts
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");

            helper.setTo(toEmail);
            helper.setSubject(subject);
            helper.setText(htmlContent, true); // true = HTML content

            // Set the display "From" address — visible to the recipient
            InternetAddress fromAddress = new InternetAddress();
            fromAddress.setAddress(fromEmail);
            fromAddress.setPersonal(fromName);
            helper.setFrom(fromAddress);

            // Set Reply-To so replies go to the brand email, not the SMTP account
            helper.setReplyTo(fromEmail);

            for (Map.Entry<String, String> header : headers.entrySet()) {
                message.setHeader(header.getKey(), header.getValue());
            }

            javaMailSender.send(message);

            // Generate a synthetic message ID (SMTP doesn't always return one)
            String messageId = "smtp-" + UUID.randomUUID();
            log.info("SMTP sent to {}: {}", toEmail, subject);
            return messageId;

        } catch (MessagingException | UnsupportedEncodingException e) {
            log.error("SMTP failed to send to {}: {}", toEmail, e.getMessage());
            return null;
        }
    }
}
