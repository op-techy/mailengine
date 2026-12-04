package com.mailengine.mailengine.service;

import java.util.Map;

/**
 * Unified interface for sending a single email.
 *
 * <p>Having an interface rather than a concrete class allows the application to
 * swap delivery mechanisms without changing any calling code. Think of it like
 * a universal power adapter — the laptop (calling service) doesn't care whether
 * it's plugged into a UK or US socket; the adapter handles the difference.
 *
 * <p>Implementations:
 * <ul>
 *   <li>{@link MockEmailSender} — active when profile {@code mock-email} is set.
 *       Logs to console instead of sending; useful in development.</li>
 *   <li>{@link SesEmailSender} — sends via AWS SES. Used when SES is healthy.</li>
 *   <li>{@link SmtpEmailSender} — fallback via SMTP (Brevo/Gmail).</li>
 *   <li>{@link CompositeEmailSender} — {@code @Primary} bean; tries SES first,
 *       falls back to SMTP on failure. Injected by default.</li>
 * </ul>
 */
public interface EmailSender {

    /**
     * Sends a single HTML email.
     *
     * @param toEmail     the recipient's email address
     * @param fromName    display name shown as the sender (e.g. "MailEngine Team")
     * @param fromEmail   the sending email address (must be verified in SES)
     * @param subject     the email subject line
     * @param htmlContent the fully personalised HTML body — merge tags already replaced
     * @return a unique message ID if the email was accepted; {@code null} if it failed
     */
    default String send(String toEmail, String fromName, String fromEmail,
                        String subject, String htmlContent) {
        return send(toEmail, fromName, fromEmail, subject, htmlContent, Map.of());
    }

    /**
     * Sends a single HTML email with extra headers, such as {@code List-Unsubscribe} on campaign emails.
     *
     * @param headers extra header names and values; may be empty, never {@code null}
     * @return a unique message ID if the email was accepted; {@code null} if it failed
     */
    String send(String toEmail, String fromName, String fromEmail,
                String subject, String htmlContent, Map<String, String> headers);
}
