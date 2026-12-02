package com.mailengine.mailengine.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;

import java.util.Properties;

/**
 * Configures the JavaMail {@link JavaMailSender} bean used by
 * {@link com.mailengine.mailengine.service.SmtpEmailSender} as the SMTP fallback
 * when AWS SES is unavailable or unhealthy.
 *
 * <p>Supports Brevo (formerly Sendinblue), Gmail, or any SMTP provider by
 * changing the host/port in the environment variables below.
 *
 * <p>Environment variables (only needed when emails actually go out over SMTP):
 * <pre>
 *   MAIL_HOST      — SMTP server hostname (e.g. smtp-relay.brevo.com)
 *   MAIL_PORT      — SMTP port (587 for STARTTLS, 465 for SSL)
 *   MAIL_USERNAME  — SMTP authentication username
 *   MAIL_PASSWORD  — SMTP authentication password / API key
 * </pre>
 */
@Configuration
public class MailConfig {

    /** SMTP host — defaults to {@code smtp.gmail.com} if not set. */
    @Value("${MAIL_HOST:smtp.gmail.com}")
    private String host;

    /** SMTP port — defaults to 587 (STARTTLS). */
    @Value("${MAIL_PORT:587}")
    private int port;

    /** SMTP username for authentication. */
    @Value("${MAIL_USERNAME:}")
    private String username;

    /** SMTP password or API key for authentication. */
    @Value("${MAIL_PASSWORD:}")
    private String password;

    /**
     * Creates a {@link JavaMailSender} configured for SMTP with STARTTLS.
     *
     * <p>The sender is used by {@link com.mailengine.mailengine.service.SmtpEmailSender}
     * as a fallback when SES is unavailable or unhealthy.
     *
     * @return a fully configured {@link JavaMailSenderImpl} bean
     */
    @Bean
    public JavaMailSender javaMailSender() {
        JavaMailSenderImpl mailSender = new JavaMailSenderImpl();
        mailSender.setHost(host);
        mailSender.setPort(port);
        mailSender.setUsername(username);
        mailSender.setPassword(password);

        // Enable SMTP authentication and STARTTLS encryption
        Properties props = mailSender.getJavaMailProperties();
        props.put("mail.transport.protocol", "smtp");
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.starttls.enable", "true");
        return mailSender;
    }
}
