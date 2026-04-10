package com.mailengine.mailengine.service;

/**
 * Unified interface for sending emails.
 * Implementations decide how to deliver the message (SES, SMTP, mock).
 */
public interface EmailSender {
    /**
     * Sends an email.
     * @return a unique message ID if successful, null if failed.
     */
    String send(String toEmail, String fromName, String fromEmail,
                String subject, String htmlContent);
}