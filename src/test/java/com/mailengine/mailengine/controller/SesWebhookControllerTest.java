package com.mailengine.mailengine.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailengine.mailengine.service.SesEventService;
import com.mailengine.mailengine.util.SnsMessageVerifier;
import com.mailengine.mailengine.util.SnsSubscriptionConfirmer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** A valid SNS signature only proves the message came from SNS: the topic must be ours as well. */
@ExtendWith(MockitoExtension.class)
class SesWebhookControllerTest {

    static final String OURS = "arn:aws:sns:eu-north-1:111111111111:ses-events";
    static final String THEIRS = "arn:aws:sns:eu-north-1:999999999999:attacker";

    @Mock SnsMessageVerifier verifier;
    @Mock SesEventService sesEventService;
    @Mock SnsSubscriptionConfirmer confirmer;
    final ObjectMapper objectMapper = new ObjectMapper();
    SesWebhookController controller;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        controller = new SesWebhookController(verifier, objectMapper, sesEventService, confirmer);
        mvc = MockMvcBuilders.standaloneSetup(controller).build();
        when(verifier.verifySignature(anyString())).thenReturn(true);
    }

    /** The allowed topics setting is trimmed and blank entries are ignored. */
    @Test
    void notificationFromAnAllowedTopicIsHandled() throws Exception {
        allow(" " + OURS + " ", "");

        assertThat(postFrom(OURS)).isEqualTo(200);
        verify(sesEventService).handle(any());
    }

    @Test
    void notificationFromAnyOtherTopicIsRefused() throws Exception {
        allow(OURS);

        assertThat(postFrom(THEIRS)).isEqualTo(403);
        verifyNoInteractions(sesEventService);
    }

    @Test
    void withNoTopicsConfiguredEveryTopicIsAcceptedAsBefore() throws Exception {
        allow();

        assertThat(postFrom(THEIRS)).isEqualTo(200);
        verify(sesEventService).handle(any());
    }

    /** SNS sends no bounce or complaint until the subscription is confirmed, so the app confirms it itself. */
    @Test
    void subscriptionConfirmationFromAnAllowedTopicIsConfirmed() throws Exception {
        allow(OURS);
        when(confirmer.confirm(SUBSCRIBE_URL)).thenReturn(true);

        assertThat(postSubscriptionConfirmation(OURS)).isEqualTo(200);
        verify(confirmer).confirm(SUBSCRIBE_URL);
    }

    /** A 5xx answer makes SNS send the confirmation again. */
    @Test
    void subscriptionThatCannotBeConfirmedIsAnsweredWithAnError() throws Exception {
        allow(OURS);
        when(confirmer.confirm(SUBSCRIBE_URL)).thenReturn(false);

        assertThat(postSubscriptionConfirmation(OURS)).isEqualTo(502);
    }

    @Test
    void subscriptionToAnyOtherTopicIsNotConfirmed() throws Exception {
        allow(OURS);

        assertThat(postSubscriptionConfirmation(THEIRS)).isEqualTo(403);
        verifyNoInteractions(confirmer);
    }

    @Test
    void subscriptionWithABadSignatureIsNotConfirmed() throws Exception {
        allow(OURS);
        when(verifier.verifySignature(anyString())).thenReturn(false);

        assertThat(postSubscriptionConfirmation(OURS)).isEqualTo(401);
        verifyNoInteractions(confirmer);
    }

    static final String SUBSCRIBE_URL =
            "https://sns.eu-north-1.amazonaws.com/?Action=ConfirmSubscription&TopicArn=" + OURS + "&Token=abc";

    private int postSubscriptionConfirmation(String topicArn) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "Type", "SubscriptionConfirmation", "TopicArn", topicArn, "SubscribeURL", SUBSCRIBE_URL));
        return mvc.perform(post("/webhooks/ses").contentType(MediaType.TEXT_PLAIN).content(body))
                .andReturn().getResponse().getStatus();
    }

    private void allow(String... arns) {
        ReflectionTestUtils.setField(controller, "allowedTopicArns", List.of(arns));
    }

    private int postFrom(String topicArn) throws Exception {
        String message = objectMapper.writeValueAsString(Map.of("notificationType", "Delivery"));
        String body = objectMapper.writeValueAsString(Map.of(
                "Type", "Notification", "TopicArn", topicArn, "Message", message));
        return mvc.perform(post("/webhooks/ses").contentType(MediaType.TEXT_PLAIN).content(body))
                .andReturn().getResponse().getStatus();
    }
}
