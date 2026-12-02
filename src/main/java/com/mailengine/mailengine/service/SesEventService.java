package com.mailengine.mailengine.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.entity.Recipient;
import com.mailengine.mailengine.entity.SuppressionList;
import com.mailengine.mailengine.entity.TrackingEvent;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.repository.EmailQueueRepository;
import com.mailengine.mailengine.repository.RecipientRepository;
import com.mailengine.mailengine.repository.SuppressionListRepository;
import com.mailengine.mailengine.repository.TrackingEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Locale;
import java.util.Optional;

/**
 * Acts on SES events (delivered by SNS to /webhooks/ses).
 *
 * <p>Every bounce, complaint and delivery is recorded as a tracking event. A <b>permanent</b> bounce (the
 * address doesn't exist) and a <b>complaint</b> (the person marked the email as spam) also stop all future mail
 * to that address: the recipient's status changes and the address joins the suppression list. Continuing to
 * mail such addresses harms the sender's reputation and can get the SES account suspended. Transient bounces
 * (mailbox full, temporary errors) are only recorded.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SesEventService {

    private final EmailQueueRepository emailQueueRepository;
    private final TrackingEventRepository trackingEventRepository;
    private final RecipientRepository recipientRepository;
    private final SuppressionListRepository suppressionListRepository;

    /** @param message the SES event: the parsed {@code Message} of an SNS notification */
    @Transactional
    public void handle(JsonNode message) {
        String type = message.path("notificationType").asText();
        JsonNode event;
        switch (type) {
            case "Bounce" -> event = message.path("bounce");
            case "Complaint" -> event = message.path("complaint");
            case "Delivery" -> event = message.path("delivery");
            default -> {
                log.debug("Ignoring SES notification type {}", type);
                return;
            }
        }
        String messageId = message.path("mail").path("messageId").asText();
        Optional<EmailQueue> sent = emailQueueRepository.findByMessageId(messageId);
        if (sent.isEmpty()) log.warn("No queued email for SES messageId {}", messageId);

        boolean permanentBounce = type.equals("Bounce") && "Permanent".equals(event.path("bounceType").asText());
        for (JsonNode node : event.path("recipients")) {
            // bounce/complaint list objects {"emailAddress": ...}; delivery lists plain strings
            String address = normalize(node.isTextual() ? node.asText() : node.path("emailAddress").asText());
            Recipient recipient = address.isEmpty() ? null : recipientRepository.findByEmail(address)
                    .orElse(sent.map(EmailQueue::getRecipient).orElse(null));

            sent.ifPresent(email -> record(email, recipient, type.toLowerCase(Locale.ROOT)));

            if (permanentBounce) stopMailing(address, recipient, RecipientStatus.bounced, "bounced");
            else if (type.equals("Complaint")) stopMailing(address, recipient, RecipientStatus.complained, "complaint");
        }
    }

    private void record(EmailQueue email, Recipient recipient, String eventType) {
        TrackingEvent event = new TrackingEvent();
        event.setCampaign(email.getCampaign());
        event.setRecipient(recipient != null ? recipient : email.getRecipient());
        event.setEventType(eventType);
        trackingEventRepository.save(event);
    }

    private void stopMailing(String address, Recipient recipient, RecipientStatus status, String reason) {
        if (recipient != null && recipient.getStatus() == RecipientStatus.active) {
            recipient.setStatus(status);
            recipientRepository.save(recipient);
        }
        if (!address.isEmpty() && !suppressionListRepository.existsByEmail(address)) {
            SuppressionList entry = new SuppressionList();
            entry.setEmail(address);
            entry.setReason(reason);
            suppressionListRepository.save(entry);
        }
        log.info("Stopped mailing {} ({})", address, reason);
    }

    private static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }
}
