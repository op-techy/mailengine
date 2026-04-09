package com.mailengine.mailengine.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.net.URL;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

@Slf4j
@Component
public class SnsMessageVerifier {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * Verifies the signature of an SNS message.
     * @param messageJson the raw JSON payload from SNS
     * @return true if the signature is valid
     */
    public boolean verifySignature(String messageJson) {
        try {
            JsonNode root = objectMapper.readTree(messageJson);
            String type = root.path("Type").asText();

            // SubscriptionConfirmation and Notification messages are signed
            if (!"Notification".equals(type) && !"SubscriptionConfirmation".equals(type)) {
                return false;
            }

            String signingCertUrl = root.path("SigningCertURL").asText();
            String signature = root.path("Signature").asText();

            // Fetch the certificate
            X509Certificate certificate = loadCertificate(signingCertUrl);

            // Build the string to verify
            String stringToSign = buildStringToSign(root);

            // Verify
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initVerify(certificate.getPublicKey());
            sig.update(stringToSign.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            byte[] signatureBytes = Base64.getDecoder().decode(signature);

            return sig.verify(signatureBytes);
        } catch (Exception e) {
            log.error("SNS signature verification failed", e);
            return false;
        }
    }

    private X509Certificate loadCertificate(String url) throws Exception {
        try (InputStream in = new URL(url).openStream()) {
            CertificateFactory cf = CertificateFactory.getInstance("X.509");
            return (X509Certificate) cf.generateCertificate(in);
        }
    }

    private String buildStringToSign(JsonNode root) {
        Map<String, String> signableFields = new HashMap<>();
        signableFields.put("Message", root.path("Message").asText());
        signableFields.put("MessageId", root.path("MessageId").asText());
        if (root.has("Subject") && !root.path("Subject").isNull()) {
            signableFields.put("Subject", root.path("Subject").asText());
        }
        signableFields.put("SubscribeURL", root.path("SubscribeURL").asText());
        signableFields.put("Timestamp", root.path("Timestamp").asText());
        signableFields.put("Token", root.path("Token").asText());
        signableFields.put("TopicArn", root.path("TopicArn").asText());
        signableFields.put("Type", root.path("Type").asText());

        StringBuilder sb = new StringBuilder();
        signableFields.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    if (entry.getValue() != null && !entry.getValue().isEmpty()) {
                        sb.append(entry.getKey()).append("\n").append(entry.getValue()).append("\n");
                    }
                });
        return sb.toString();
    }
}