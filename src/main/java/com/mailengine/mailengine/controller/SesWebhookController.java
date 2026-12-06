package com.mailengine.mailengine.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailengine.mailengine.service.SesEventService;
import com.mailengine.mailengine.util.SnsMessageVerifier;
import com.mailengine.mailengine.util.SnsSubscriptionConfirmer;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;

import java.io.BufferedReader;
import java.util.List;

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
 *   <li>Accept only the topics in {@code SES_SNS_TOPIC_ARNS}, when it is set.</li>
 *   <li>Confirm the subscription (first-time setup) by visiting its SubscribeURL.</li>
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
    private final SesEventService sesEventService;
    private final SnsSubscriptionConfirmer subscriptionConfirmer;

    /**
     * The SNS topics allowed to post here ({@code SES_SNS_TOPIC_ARNS}, comma-separated). A valid signature only
     * proves a message came from SNS: from any AWS account's topic. Without this list, someone could subscribe
     * this endpoint to a topic of their own and post forged bounces that suppress any address. Empty: any topic
     * is accepted (with a warning at startup), as before the setting existed.
     */
    @Value("${app.ses.sns-topic-arns:}")
    private List<String> allowedTopicArns = List.of();

    @PostConstruct
    void warnIfAnyTopicIsAccepted() {
        if (allowedTopics().isEmpty()) {
            log.warn("SES_SNS_TOPIC_ARNS is not set: /webhooks/ses accepts messages from any SNS topic. "
                    + "Set it to your SES notification topic ARN(s).");
        }
    }

    private List<String> allowedTopics() {
        return allowedTopicArns == null ? List.of()
                : allowedTopicArns.stream().map(String::trim).filter(arn -> !arn.isEmpty()).toList();
    }

    /**
     * Receives and processes an SNS notification from AWS.
     *
     * <p>POST /webhooks/ses
     *
     * <p>AWS sends two message types:
     * <ul>
     *   <li>{@code SubscriptionConfirmation} — sent once when you first subscribe an
     *       HTTP endpoint to an SNS topic. The subscription is confirmed by visiting its
     *       SubscribeURL ({@link SnsSubscriptionConfirmer}); if that fails the answer is 502,
     *       so SNS tries again.</li>
     *   <li>{@code Notification} — contains the SES event (bounce, delivery, complaint)
     *       as a nested JSON string in the {@code Message} field.</li>
     * </ul>
     *
     * <p>Messages with an invalid signature are rejected, so nobody can spoof SES events.
     *
     * @param request the raw HTTP request from SNS
     * @return 200 OK if processed, 400/401/403/500/502 on errors
     */
    @PostMapping("/ses")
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

        if (!snsMessageVerifier.verifySignature(body)) {
            log.warn("SNS signature verification failed");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Invalid signature");
        }

        try {
            JsonNode root = objectMapper.readTree(body);
            String type = root.path("Type").asText();

            List<String> allowed = allowedTopics();
            String topicArn = root.path("TopicArn").asText();
            if (!allowed.isEmpty() && !allowed.contains(topicArn)) {
                log.warn("Rejected SNS message from unknown topic {}", topicArn);
                return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Unknown topic");
            }

            if ("SubscriptionConfirmation".equals(type)) {
                if (subscriptionConfirmer.confirm(root.path("SubscribeURL").asText())) {
                    return ResponseEntity.ok("Subscription confirmed");
                }
                return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body("Subscription not confirmed");
            }

            if ("Notification".equals(type)) {
                String message = root.path("Message").asText();
                JsonNode messageNode = objectMapper.readTree(message);
                sesEventService.handle(messageNode);
                return ResponseEntity.ok("OK");
            }

            return ResponseEntity.ok("Ignored");

        } catch (Exception e) {
            log.error("Error processing SNS webhook", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Error");
        }
    }

}
