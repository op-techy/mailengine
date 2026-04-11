package com.mailengine.mailengine.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.ses.SesClient;
import software.amazon.awssdk.services.ses.model.*;

/**
 * Sends emails via AWS Simple Email Service (SES).
 *
 * <p>Only registered as a Spring bean if an {@link SesClient} bean is present
 * in the application context ({@code @ConditionalOnBean}). This prevents Spring
 * from failing to start if the SES SDK is on the classpath but not configured.
 *
 * <p>The {@link SesClient} is injected from {@link com.mailengine.mailengine.config.AwsConfig}.
 * Credentials come from environment variables ({@code AWS_ACCESS_KEY_ID} and
 * {@code AWS_SECRET_ACCESS_KEY}).
 *
 * <p>Before this sender will work in production:
 * <ol>
 *   <li>Verify your sending domain in the SES console (add DNS records).</li>
 *   <li>Request production access to exit SES sandbox mode.</li>
 *   <li>Add SPF, DKIM, and DMARC DNS records for deliverability.</li>
 *   <li>Set up SNS topics for bounce/complaint/delivery events.</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBean(SesClient.class)
public class SesEmailSender implements EmailSender {

    private final SesClient sesClient;

    /**
     * Sends a single HTML email via AWS SES.
     *
     * <p>Constructs the {@code From} header as: {@code "Display Name <email@domain.com>"}
     * which is how most email clients display the sender.
     *
     * @param toEmail     recipient address
     * @param fromName    display name (e.g. "MailEngine Team")
     * @param fromEmail   verified SES sending address
     * @param subject     email subject line
     * @param htmlContent fully personalised HTML body
     * @return the SES message ID if accepted; {@code null} on any failure
     */
    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent) {
        try {
            // SES expects "Display Name <address@domain.com>" in the Source field
            String fromHeader = fromName + " <" + fromEmail + ">";

            SendEmailRequest request = SendEmailRequest.builder()
                    .destination(Destination.builder().toAddresses(toEmail).build())
                    .message(Message.builder()
                            .subject(Content.builder()
                                    .data(subject).charset("UTF-8").build())
                            .body(Body.builder()
                                    .html(Content.builder()
                                            .data(htmlContent).charset("UTF-8").build())
                                    .build())
                            .build())
                    .source(fromHeader)
                    .build();

            SendEmailResponse response = sesClient.sendEmail(request);
            log.debug("SES accepted email to {} — messageId: {}", toEmail, response.messageId());
            // Return the SES message ID so the worker can store it for webhook matching
            return response.messageId();

        } catch (MessageRejectedException e) {
            // SES rejected the message content — usually a formatting or spam-score issue
            log.error("SES rejected email to {}: {}", toEmail, e.getMessage());
            return null;
        } catch (MailFromDomainNotVerifiedException e) {
            // The sending domain has not been verified in SES — check the console
            log.error("From domain not verified for {}: {}", fromEmail, e.getMessage());
            return null;
        } catch (Exception e) {
            // Catch-all: network errors, throttling, SDK issues
            log.error("Unexpected SES error sending to {}: {}", toEmail, e.getMessage());
            return null;
        }
    }

    /**
     * Checks whether SES is reachable and the credentials have the required permissions.
     *
     * <p>Calls {@code getSendQuota} — a lightweight read-only SES operation. If it
     * succeeds, SES is considered healthy and {@link CompositeEmailSender} will use
     * SES as the primary sender. Requires the {@code ses:GetSendQuota} IAM permission.
     *
     * @return {@code true} if SES is healthy and usable; {@code false} otherwise
     */
    public boolean isHealthy() {
        try {
            sesClient.getSendQuota();
            log.info("SES health check passed");
            return true;
        } catch (Exception e) {
            log.warn("SES health check failed: {}", e.getMessage());
            return false;
        }
    }
}
