package com.mailengine.mailengine.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.services.ses.SesClient;
import software.amazon.awssdk.services.ses.model.*;

@Slf4j
@Service
@RequiredArgsConstructor
@Profile("!mock-email")   // ← Only active when mock-email profile is NOT active
public class SesEmailSender implements EmailSender {

    private final SesClient sesClient;

    @Override
    public boolean send(String toEmail,
                        String fromName,
                        String fromEmail,
                        String subject,
                        String htmlContent) {
        try {
            String fromHeader = fromName + " <" + fromEmail + ">";

            SendEmailRequest request = SendEmailRequest.builder()
                    .destination(Destination.builder()
                            .toAddresses(toEmail)
                            .build())
                    .message(Message.builder()
                            .subject(Content.builder()
                                    .data(subject)
                                    .charset("UTF-8")
                                    .build())
                            .body(Body.builder()
                                    .html(Content.builder()
                                            .data(htmlContent)
                                            .charset("UTF-8")
                                            .build())
                                    .build())
                            .build())
                    .source(fromHeader)
                    .build();

            SendEmailResponse response = sesClient.sendEmail(request);
            log.debug("SES accepted email to {} ? messageId: {}", toEmail, response.messageId());
            return true;

        } catch (MessageRejectedException e) {
            log.error("SES rejected email to {}: {}", toEmail, e.getMessage());
            return false;
        } catch (MailFromDomainNotVerifiedException e) {
            log.error("From domain not verified for {}: {}", fromEmail, e.getMessage());
            return false;
        } catch (Exception e) {
            log.error("Unexpected error sending to {}: {}", toEmail, e.getMessage());
            return false;
        }
    }
}