package com.mailengine.mailengine.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailengine.mailengine.service.SesEventService;
import com.mailengine.mailengine.util.SnsMessageVerifier;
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
    final ObjectMapper objectMapper = new ObjectMapper();
    SesWebhookController controller;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        controller = new SesWebhookController(verifier, objectMapper, sesEventService);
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
