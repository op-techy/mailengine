package com.mailengine.mailengine.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.entity.TrackingEvent;
import com.mailengine.mailengine.repository.EmailQueueRepository;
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
    private final EmailQueueRepository emailQueueRepository;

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
        String messageId = mail.path("messageId").asText();

        Optional<EmailQueue> queueOpt = emailQueueRepository.findByMessageId(messageId);
        if (queueOpt.isEmpty()) {
            log.warn("EmailQueue not found for messageId: {}", messageId);
            return;
        }

        EmailQueue queue = queueOpt.get();
        TrackingEvent event = new TrackingEvent();
        event.setCampaign(queue.getCampaign());
        event.setRecipient(queue.getRecipient());
        event.setEventType(eventType);
        event.setCreatedAt(Instant.now());
        trackingEventRepository.save(event);

        log.info("SES event recorded: type={}, email={}, campaign={}",
                eventType, email, queue.getCampaign().getId());
    }
}