package com.mailengine.mailengine.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Checks that a message posted to /webhooks/ses really comes from AWS SNS, following AWS's verification steps.
 *
 * <ol>
 *   <li>The signing certificate must be served over https by SNS itself ({@code sns.<region>.amazonaws.com}).
 *       Otherwise anyone could sign a forged bounce with their own key and point {@code SigningCertURL} at
 *       their own certificate.</li>
 *   <li>The "string to sign" is rebuilt from exactly the fields AWS signs for that message type.</li>
 *   <li>The signature is checked with SHA1withRSA ({@code SignatureVersion} 1, the SNS default) or
 *       SHA256withRSA (version 2).</li>
 * </ol>
 */
@Slf4j
@Component
public class SnsMessageVerifier {

    private static final Pattern SNS_HOST = Pattern.compile("^sns\\.[a-z0-9-]+\\.amazonaws\\.com(\\.cn)?$");

    private static final List<String> NOTIFICATION_FIELDS =
            List.of("Message", "MessageId", "Subject", "Timestamp", "TopicArn", "Type");
    private static final List<String> SUBSCRIPTION_FIELDS =
            List.of("Message", "MessageId", "SubscribeURL", "Timestamp", "Token", "TopicArn", "Type");

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Function<URI, X509Certificate> certificateLoader;
    /** SNS reuses a handful of certificates; caching avoids a download per webhook. */
    private final ConcurrentHashMap<URI, X509Certificate> certificates = new ConcurrentHashMap<>();

    public SnsMessageVerifier() {
        this(SnsMessageVerifier::download);
    }

    /** For tests: supply certificates without network access. */
    SnsMessageVerifier(Function<URI, X509Certificate> certificateLoader) {
        this.certificateLoader = certificateLoader;
    }

    public boolean verifySignature(String messageJson) {
        try {
            JsonNode root = objectMapper.readTree(messageJson);
            String type = root.path("Type").asText();
            List<String> signedFields = switch (type) {
                case "Notification" -> NOTIFICATION_FIELDS;
                case "SubscriptionConfirmation", "UnsubscribeConfirmation" -> SUBSCRIPTION_FIELDS;
                default -> null;
            };
            if (signedFields == null) return false;

            String algorithm = switch (root.path("SignatureVersion").asText("1")) {
                case "1" -> "SHA1withRSA";
                case "2" -> "SHA256withRSA";
                default -> null;
            };
            if (algorithm == null) return false;

            URI certUrl = trustedCertificateUrl(root.path("SigningCertURL").asText());
            if (certUrl == null) {
                log.warn("Rejected SNS message: untrusted SigningCertURL {}", root.path("SigningCertURL").asText());
                return false;
            }
            X509Certificate certificate = certificates.computeIfAbsent(certUrl, certificateLoader);

            Signature signature = Signature.getInstance(algorithm);
            signature.initVerify(certificate.getPublicKey());
            signature.update(stringToSign(root, signedFields).getBytes(StandardCharsets.UTF_8));
            return signature.verify(Base64.getDecoder().decode(root.path("Signature").asText()));
        } catch (Exception e) {
            log.warn("SNS signature verification failed: {}", e.getMessage());
            return false;
        }
    }

    /** Returns the URL if it is an https .pem served by an SNS endpoint, otherwise {@code null}. */
    static URI trustedCertificateUrl(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            URI uri = URI.create(url);
            boolean trusted = "https".equals(uri.getScheme())
                    && uri.getHost() != null && SNS_HOST.matcher(uri.getHost()).matches()
                    && uri.getPort() == -1
                    && uri.getRawUserInfo() == null
                    && uri.getPath() != null && uri.getPath().endsWith(".pem");
            return trusted ? uri : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** "Key\nValue\n" for each signed field present, in AWS's (alphabetical) order. Subject and others are optional. */
    static String stringToSign(JsonNode root, List<String> fields) {
        StringBuilder sb = new StringBuilder();
        for (String field : fields) {
            JsonNode value = root.get(field);
            if (value == null || value.isNull()) continue;
            sb.append(field).append('\n').append(value.asText()).append('\n');
        }
        return sb.toString();
    }

    private static X509Certificate download(URI url) {
        try (InputStream in = url.toURL().openStream()) {
            return (X509Certificate) CertificateFactory.getInstance("X.509").generateCertificate(in);
        } catch (Exception e) {
            throw new IllegalStateException("Could not load SNS certificate " + url, e);
        }
    }
}
