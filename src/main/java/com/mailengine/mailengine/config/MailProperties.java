package com.mailengine.mailengine.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * Typed configuration properties for Spring Mail, bound from the
 * {@code spring.mail.*} prefix in {@code application.yaml}.
 *
 * <p>These properties are an alternative access point to the same SMTP settings
 * used by {@link MailConfig}. They allow Spring's auto-configuration to also
 * pick up SMTP settings if the {@code spring.mail} prefix is used directly.
 *
 * <p>Typical {@code application.yaml} equivalent:
 * <pre>
 *   spring:
 *     mail:
 *       host: smtp-relay.brevo.com
 *       port: 587
 *       username: ${MAIL_USERNAME}
 *       password: ${MAIL_PASSWORD}
 * </pre>
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "spring.mail")
public class MailProperties {

    /** SMTP host — defaults to Gmail if not configured. */
    private String host = "smtp.gmail.com";

    /** SMTP port — defaults to 587 (STARTTLS). */
    private int port = 587;

    /** SMTP authentication username. */
    private String username;

    /** SMTP authentication password or API key. */
    private String password;
}
