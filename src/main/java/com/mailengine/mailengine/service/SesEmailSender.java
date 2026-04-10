package com.mailengine.mailengine.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.services.ses.SesClient;
import software.amazon.awssdk.services.ses.model.*;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnBean(SesClient.class)
public class SesEmailSender implements EmailSender {

    private final SesClient sesClient;

    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent) {
        try {
            String fromHeader = fromName + " <" + fromEmail + ">";
            SendEmailRequest request = SendEmailRequest.builder()
                    .destination(Destination.builder().toAddresses(toEmail).build())
                    .message(Message.builder()
                            .subject(Content.builder().data(subject).charset("UTF-8").build())
                            .body(Body.builder()
                                    .html(Content.builder().data(htmlContent).charset("UTF-8").build())
                                    .build())
                            .build())
                    .source(fromHeader)
                    .build();

            SendEmailResponse response = sesClient.sendEmail(request);
            log.debug("SES sent email to {} - messageId: {}", toEmail, response.messageId());
            return response.messageId();
        } catch (MessageRejectedException e) {
            log.error("SES rejected email to {}: {}", toEmail, e.getMessage());
            return null;
        } catch (MailFromDomainNotVerifiedException e) {
            log.error("From domain not verified for {}: {}", fromEmail, e.getMessage());
            return null;
        } catch (Exception e) {
            log.error("Unexpected SES error for {}: {}", toEmail, e.getMessage());
            return null;
        }
    }

    /**
     * Performs a quick health check to determine if SES is usable.
     * Tries to call getSendQuota – a lightweight operation that requires
     * ses:GetSendQuota permission. If it succeeds, SES is considered healthy.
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