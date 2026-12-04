package com.mailengine.mailengine.service;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import software.amazon.awssdk.services.ses.SesClient;
import software.amazon.awssdk.services.ses.model.SendRawEmailRequest;
import software.amazon.awssdk.services.ses.model.SendRawEmailResponse;

import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Extra headers (List-Unsubscribe) reach the message whichever sender delivers it. */
class EmailHeadersTest {

    private static final Map<String, String> HEADERS = Map.of(
            "List-Unsubscribe", "<https://mail.example.test/track/unsubscribe/tok>",
            "List-Unsubscribe-Post", "List-Unsubscribe=One-Click");

    @Test
    void sesSendsARawMessageWithTheHeaders() throws Exception {
        SesClient ses = mock(SesClient.class);
        when(ses.sendRawEmail(any(SendRawEmailRequest.class)))
                .thenReturn(SendRawEmailResponse.builder().messageId("ses-1").build());

        String id = new SesEmailSender(ses).send("to@example.test", "Team", "team@example.test", "Hi",
                "<p>Hello</p>", HEADERS);

        assertThat(id).as("the SES message id still comes back for webhook matching").isEqualTo("ses-1");
        ArgumentCaptor<SendRawEmailRequest> request = ArgumentCaptor.forClass(SendRawEmailRequest.class);
        verify(ses).sendRawEmail(request.capture());
        MimeMessage sent = new MimeMessage(Session.getInstance(new Properties()),
                new ByteArrayInputStream(request.getValue().rawMessage().data().asByteArray()));
        assertThat(sent.getHeader("List-Unsubscribe", null)).isEqualTo("<https://mail.example.test/track/unsubscribe/tok>");
        assertThat(sent.getHeader("List-Unsubscribe-Post", null)).isEqualTo("List-Unsubscribe=One-Click");
        assertThat(sent.getHeader("From", null)).isEqualTo("Team <team@example.test>");
        assertThat(sent.getHeader("To", null)).isEqualTo("to@example.test");
        assertThat(sent.getSubject()).isEqualTo("Hi");
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
        sent.writeTo(body);
        assertThat(body.toString()).contains("<p>Hello</p>");
    }

    @Test
    void smtpSetsTheHeaders() throws Exception {
        JavaMailSenderImpl mail = spy(new JavaMailSenderImpl());
        mail.setUsername("user");
        doNothing().when(mail).send(any(MimeMessage.class));

        new SmtpEmailSender(mail).send("to@example.test", "Team", "team@example.test", "Hi", "<p>Hello</p>", HEADERS);

        ArgumentCaptor<MimeMessage> sent = ArgumentCaptor.forClass(MimeMessage.class);
        verify(mail).send(sent.capture());
        assertThat(sent.getValue().getHeader("List-Unsubscribe", null))
                .isEqualTo("<https://mail.example.test/track/unsubscribe/tok>");
        assertThat(sent.getValue().getHeader("List-Unsubscribe-Post", null)).isEqualTo("List-Unsubscribe=One-Click");
    }
}
