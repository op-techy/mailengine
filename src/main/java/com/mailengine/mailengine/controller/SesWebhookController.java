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
 * Receives AWS SNS webhook notifications about SES email events.
 *
 * <p>Base path: {@code /webhooks}
 * <p><strong>Auth: NONE</strong> — must be listed in the permit-all rules in
 * {@link com.mailengine.mailengine.security.SecurityConfig}. AWS SNS cannot
 * send a JWT with its requests.
 *
 * <p>AWS SES publishes delivery, bounce, and complaint events to an SNS topic.
 * SNS then HTTP-POSTs those events to this endpoint. We:
 * <ol>
 *   <li>Verify the SNS message signature to prevent spoofing.</li>
 *   <li>Handle subscription confirmation (first-time setup).</li>
 *   <li>Process notifications by creating {@link TrackingEvent} rows.</li>
 * </ol>
 *
 * <p><strong>Important:</strong> This endpoint must respond in under 3 seconds.
 * If it is slow, SNS will retry and you get duplicate events. Keep processing
 * minimal — offload heavy work to async jobs if needed.
 *
 * <p>Setup (one-time in AWS Console):
 * <ol>
 *   <li>Create an SNS topic for each event type: Bounce, Delivery, Complaint.</li>
 *   <li>Point each topic to a subscription that POSTs to this endpoint URL.</li>
 *   <li>Set the SES Configuration Set to publish events to those topics.</li>
 * </ol>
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
     * Receives and processes an SNS notification from AWS.
     *
     * <p>POST /webhooks/ses
     *
     * <p>AWS sends two message types:
     * <ul>
     *   <li>{@code SubscriptionConfirmation} — sent once when you first subscribe an
     *       HTTP endpoint to an SNS topic. Logging the SubscribeURL here; in production
     *       you should automatically visit it via a RestTemplate call.</li>
     *   <li>{@code Notification} — contains the SES event (bounce, delivery, complaint)
     *       as a nested JSON string in the {@code Message} field.</li>
     * </ul>
     *
     * @param request the raw HTTP request from SNS
     * @return 200 OK if processed, 400/401/500 on errors
     */
    @PostMapping("/ses")
    @Transactional
    public ResponseEntity<String> handleSesWebhook(HttpServletRequest request) {
        // Read the raw body — SNS sends plain JSON text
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

        // Reject messages with invalid signatures to prevent spoofed webhooks
        if (!snsMessageVerifier.verifySignature(body)) {
            log.warn("SNS signature verification failed");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Invalid signature");
        }

        try {
            JsonNode root = objectMapper.readTree(body);
            String type = root.path("Type").asText();

            if ("SubscriptionConfirmation".equals(type)) {
                // Log the URL; in production you would programmatically visit it
                String subscribeUrl = root.path("SubscribeURL").asText();
                log.info("SNS Subscription Confirmation. Visit to confirm: {}", subscribeUrl);
                return ResponseEntity.ok("Subscription confirmed");
            }

            if ("Notification".equals(type)) {
                // The actual SES event is JSON-encoded inside the Message string field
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

    /**
     * Dispatches the SES notification to the appropriate handler based on type.
     *
     * @param messageNode the parsed SES event JSON
     */
    private void processSesNotification(JsonNode messageNode) {
        String notificationType = messageNode.path("notificationType").asText();
        JsonNode mail = messageNode.path("mail");
        JsonNode event;

        switch (notificationType) {
            case "Bounce"    -> event = messageNode.path("bounce");
            case "Complaint" -> event = messageNode.path("complaint");
            case "Delivery"  -> event = messageNode.path("delivery");
            default -> {
                log.debug("Unhandled SES notification type: {}", notificationType);
                return;
            }
        }

        // Each event can affect multiple recipients (e.g. group bounce)
        for (JsonNode recipientNode : event.path("recipients")) {
            String email = recipientNode.path("emailAddress").asText();
            processEventForRecipient(notificationType.toLowerCase(), email, mail);
        }
    }

    /**
     * Looks up the email queue row by SES messageId and creates a tracking event.
     *
     * <p>We store the SES messageId on the {@link EmailQueue} row when we send
     * each email (see {@link com.mailengine.mailengine.worker.EmailSenderWorker}).
     * This lets us precisely match bounce/delivery/complaint events back to the
     * original campaign and recipient.
     *
     * @param eventType "bounce", "delivery", or "complaint"
     * @param email     the affected recipient email address
     * @param mail      the SNS {@code mail} node containing the SES messageId
     */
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

        log.info("SES event: type={}, email={}, campaign={}",
                eventType, email, queue.getCampaign().getId());
    }
}
