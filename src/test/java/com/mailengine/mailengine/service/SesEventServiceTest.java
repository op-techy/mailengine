package com.mailengine.mailengine.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailengine.mailengine.entity.Campaign;
import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.entity.Recipient;
import com.mailengine.mailengine.entity.TrackingEvent;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.repository.EmailQueueRepository;
import com.mailengine.mailengine.repository.RecipientRepository;
import com.mailengine.mailengine.repository.SuppressionListRepository;
import com.mailengine.mailengine.repository.TrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SesEventServiceTest {

    @Mock EmailQueueRepository emailQueueRepository;
    @Mock TrackingEventRepository trackingEventRepository;
    @Mock RecipientRepository recipientRepository;
    @Mock SuppressionListRepository suppressionListRepository;
    SesEventService service;

    private final ObjectMapper json = new ObjectMapper();
    private Recipient recipient;

    @BeforeEach
    void anEmailWasSentToAnn() {
        service = new SesEventService(emailQueueRepository, trackingEventRepository, recipientRepository,
                new SuppressionService(suppressionListRepository, recipientRepository));
        recipient = new Recipient();
        recipient.setId(5L);
        recipient.setEmail("ann@x.test");
        recipient.setStatus(RecipientStatus.active);
        EmailQueue sent = new EmailQueue();
        sent.setCampaign(new Campaign());
        sent.setRecipient(recipient);
        when(emailQueueRepository.findByMessageId("m-1")).thenReturn(Optional.of(sent));
        when(recipientRepository.findByEmail("ann@x.test")).thenReturn(Optional.of(recipient));
    }

    @Test
    void permanentBounceStopsAllMailToTheAddress() throws Exception {
        service.handle(event("""
                {"notificationType":"Bounce","mail":{"messageId":"m-1"},
                 "bounce":{"bounceType":"Permanent","bouncedRecipients":[],"recipients":[{"emailAddress":"Ann@X.test"}]}}"""));

        assertThat(recipient.getStatus()).isEqualTo(RecipientStatus.bounced);
        assertThat(suppressed()).containsExactly("ann@x.test", "bounced");
        assertThat(recordedType()).isEqualTo("bounce");
    }

    @Test
    void transientBounceIsOnlyRecorded() throws Exception {
        service.handle(event("""
                {"notificationType":"Bounce","mail":{"messageId":"m-1"},
                 "bounce":{"bounceType":"Transient","recipients":[{"emailAddress":"ann@x.test"}]}}"""));

        assertThat(recipient.getStatus()).isEqualTo(RecipientStatus.active);
        verify(suppressionListRepository, never()).insertIfAbsent(any(), any());
        assertThat(recordedType()).isEqualTo("bounce");
    }

    @Test
    void complaintStopsAllMailToTheAddress() throws Exception {
        service.handle(event("""
                {"notificationType":"Complaint","mail":{"messageId":"m-1"},
                 "complaint":{"recipients":[{"emailAddress":"ann@x.test"}]}}"""));

        assertThat(recipient.getStatus()).isEqualTo(RecipientStatus.complained);
        assertThat(suppressed()[1]).isEqualTo("complaint");
    }

    @Test
    void unsubscribedRecipientKeepsTheirStatusButIsStillSuppressed() throws Exception {
        recipient.setStatus(RecipientStatus.unsubscribed);

        service.handle(event("""
                {"notificationType":"Bounce","mail":{"messageId":"m-1"},
                 "bounce":{"bounceType":"Permanent","recipients":[{"emailAddress":"ann@x.test"}]}}"""));

        assertThat(recipient.getStatus()).isEqualTo(RecipientStatus.unsubscribed);
        assertThat(suppressed()[1]).isEqualTo("bounced");
    }

    @Test
    void bounceForAnUnknownMessageStillSuppressesTheAddress() throws Exception {
        service.handle(event("""
                {"notificationType":"Bounce","mail":{"messageId":"unknown"},
                 "bounce":{"bounceType":"Permanent","recipients":[{"emailAddress":"ann@x.test"}]}}"""));

        verify(trackingEventRepository, never()).save(any());
        assertThat(recipient.getStatus()).isEqualTo(RecipientStatus.bounced);
        assertThat(suppressed()[0]).isEqualTo("ann@x.test");
    }

    @Test
    void deliveryIsOnlyRecorded() throws Exception {
        service.handle(event("""
                {"notificationType":"Delivery","mail":{"messageId":"m-1"},
                 "delivery":{"recipients":["ann@x.test"]}}"""));

        assertThat(recordedType()).isEqualTo("delivery");
        assertThat(recipient.getStatus()).isEqualTo(RecipientStatus.active);
        verify(suppressionListRepository, never()).insertIfAbsent(any(), any());
    }

    @Test
    void otherNotificationTypesAreIgnored() throws Exception {
        service.handle(event("{\"notificationType\":\"Send\",\"mail\":{\"messageId\":\"m-1\"}}"));

        verifyNoInteractions(trackingEventRepository, suppressionListRepository);
    }

    private JsonNode event(String text) throws Exception {
        return json.readTree(text);
    }

    /** The address and reason added to the suppression list. */
    private String[] suppressed() {
        ArgumentCaptor<String> email = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> reason = ArgumentCaptor.forClass(String.class);
        verify(suppressionListRepository).insertIfAbsent(email.capture(), reason.capture());
        return new String[]{email.getValue(), reason.getValue()};
    }

    private String recordedType() {
        ArgumentCaptor<TrackingEvent> c = ArgumentCaptor.forClass(TrackingEvent.class);
        verify(trackingEventRepository).save(c.capture());
        return c.getValue().getEventType();
    }
}
