package com.mailengine.mailengine.service;

public interface EmailSender {
    /**
     * Sends a single email.
     *
     * @param toEmail      recipient email address
     * @param fromName     display name of sender
     * @param fromEmail    sender email address
     * @param subject      email subject line
     * @param htmlContent  fully personalized HTML body
     * @return the provider-specific message ID if successful, null otherwise
     */
    String send(String toEmail, String fromName, String fromEmail,
                String subject, String htmlContent);
}