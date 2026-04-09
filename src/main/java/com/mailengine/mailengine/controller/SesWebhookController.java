package com.mailengine.mailengine.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailengine.mailengine.entity.Campaign;
import com.mailengine.mailengine.entity.Recipient;
import com.mailengine.mailengine.entity.TrackingEvent;
import com.mailengine.mailengine.repository.CampaignRepository;
import com.mailengine.mailengine.repository.RecipientRepository;
import com.mailengine.mailengine.repository.TrackingEventRepository;
import com.mailengine.mailengine.util.SnsMessageVerifier;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.io.BufferedReader;
import java.time.Instant;
import java.util.Optional;

/**
 * Handles AWS SNS webhooks for SES events (bounces, complaints, deliveries).
 * Endpoint: POST /webhooks/ses
 * This endpoint is public (no auth) and must be added to SecurityConfig permitAll.
 */
@Slf4j
@RestController
@RequestMapping("/webhooks")
@RequiredArgsConstructor
public class SesWebhookController {

    private final SnsMessageVerifier snsMessageVerifier;
    private final ObjectMapper objectMapper;
    private final TrackingEventRepository trackingEventRepository;
    private final CampaignRepository campaignRepository;
    private final RecipientRepository recipientRepository;

    /**
     * Receives SNS notifications from AWS.
     * AWS sends two types: SubscriptionConfirmation and Notification.
     */
    @PostMapping("/ses")
    @Transactional
    public ResponseEntity<String> handleSesWebhook(HttpServletRequest request) {
        String body;
        try (BufferedReader reader = request.getReader()) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
            body = sb.toString();
        } catch (Exception e) {
            log.error("Failed to read SNS request body", e);
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("Invalid request");
        }

        // Verify signature
        if (!snsMessageVerifier.verifySignature(body)) {
            log.warn("SNS signature verification failed");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Invalid signature");
        }

        try {
            JsonNode root = objectMapper.readTree(body);
            String type = root.path("Type").asText();

            if ("SubscriptionConfirmation".equals(type)) {
                // Confirm subscription by visiting the SubscribeURL
                String subscribeUrl = root.path("SubscribeURL").asText();
                log.info("SNS Subscription Confirmation received. Visit: {}", subscribeUrl);
                // In production, you might automatically visit the URL via RestTemplate.
                return ResponseEntity.ok("Subscription confirmed");
            }

            if ("Notification".equals(type)) {
                String message = root.path("Message").asText();
                JsonNode messageNode = objectMapper.readTree(message);
                processSesNotification(messageNode);
                return ResponseEntity.ok("OK");
            }

            return ResponseEntity.ok("Ignored");
        } catch (Exception e) {
            log.error("Error processing SNS webhook", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error");
        }
    }

    private void processSesNotification(JsonNode messageNode) {
        String notificationType = messageNode.path("notificationType").asText();
        JsonNode mail = messageNode.path("mail");
        JsonNode event = null;

        switch (notificationType) {
            case "Bounce"    -> event = messageNode.path("bounce");
            case "Complaint" -> event = messageNode.path("complaint");
            case "Delivery"  -> event = messageNode.path("delivery");
            default -> {
                log.debug("Unhandled SES notification type: {}", notificationType);
                return;
            }
        }

        // Extract recipient email addresses
        for (JsonNode recipientNode : event.path("recipients")) {
            String email = recipientNode.path("emailAddress").asText();
            processEventForRecipient(notificationType.toLowerCase(), email, mail);
        }
    }

    private void processEventForRecipient(String eventType, String email, JsonNode mail) {
        // Find the recipient by email (could be multiple campaigns; we need more context)
        // SES messages include a "messageId" that corresponds to our EmailQueue.messageId
        String messageId = mail.path("messageId").asText();

        // Ideally, we'd look up EmailQueue by messageId to get campaign and recipient.
        // For now, we'll search by email and assume the most recent campaign.
        Optional<Recipient> recipientOpt = recipientRepository.findByEmail(email);
        if (recipientOpt.isEmpty()) {
            log.warn("Recipient not found for SES event: {}", email);
            return;
        }
        Recipient recipient = recipientOpt.get();

        // Find the campaign - this is tricky without messageId mapping.
        // As a fallback, we can query the most recent campaign sent to this recipient.
        // For production, store messageId in EmailQueue and look it up.
        Optional<Campaign> campaignOpt = findCampaignByRecipientAndMessageId(recipient, messageId);
        if (campaignOpt.isEmpty()) {
            log.warn("Campaign not found for SES event: email={}, messageId={}", email, messageId);
            return;
        }

        TrackingEvent event = new TrackingEvent();
        event.setCampaign(campaignOpt.get());
        event.setRecipient(recipient);
        event.setEventType(eventType);
        event.setCreatedAt(Instant.now());
        trackingEventRepository.save(event);

        log.info("SES event recorded: type={}, email={}, campaign={}",
                eventType, email, campaignOpt.get().getId());
    }

    private Optional<Campaign> findCampaignByRecipientAndMessageId(Recipient recipient, String messageId) {
        // Placeholder – we need EmailQueue.messageId to map properly.
        // For now, return the most recent campaign sent to this recipient.
        return campaignRepository.findFirstByRecipientIdOrderByCreatedAtDesc(recipient.getId());
    }
}