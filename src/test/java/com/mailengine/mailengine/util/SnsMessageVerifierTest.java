package com.mailengine.mailengine.util;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Signs messages exactly as AWS SNS documents it, with our own RSA key, and checks the verifier accepts
 * genuine messages and rejects forged or tampered ones. The certificate is supplied without network access.
 */
class SnsMessageVerifierTest {

    private static final String CERT_URL = "https://sns.us-east-1.amazonaws.com/SimpleNotificationService-abc.pem";

    private final ObjectMapper json = new ObjectMapper();
    private KeyPair awsKey;
    private final AtomicInteger downloads = new AtomicInteger();
    private SnsMessageVerifier verifier;

    @BeforeEach
    void setUp() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        awsKey = generator.generateKeyPair();
        X509Certificate certificate = mock(X509Certificate.class);
        when(certificate.getPublicKey()).thenReturn(awsKey.getPublic());
        verifier = new SnsMessageVerifier(url -> {
            downloads.incrementAndGet();
            return certificate;
        });
    }

    @Test
    void genuineNotificationWithSignatureVersion1IsAccepted() throws Exception {
        assertThat(verifier.verifySignature(signedNotification("1", CERT_URL, awsKey))).isTrue();
    }

    @Test
    void genuineNotificationWithSignatureVersion2IsAccepted() throws Exception {
        assertThat(verifier.verifySignature(signedNotification("2", CERT_URL, awsKey))).isTrue();
    }

    @Test
    void genuineSubscriptionConfirmationIsAccepted() throws Exception {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Type", "SubscriptionConfirmation");
        m.put("MessageId", "id-2");
        m.put("Token", "tok");
        m.put("TopicArn", "arn:aws:sns:us-east-1:1:ses");
        m.put("Message", "You have chosen to subscribe");
        m.put("SubscribeURL", "https://sns.us-east-1.amazonaws.com/?Action=ConfirmSubscription");
        m.put("Timestamp", "2026-12-02T10:00:00.000Z");
        String toSign = "Message\nYou have chosen to subscribe\nMessageId\nid-2\n"
                + "SubscribeURL\nhttps://sns.us-east-1.amazonaws.com/?Action=ConfirmSubscription\n"
                + "Timestamp\n2026-12-02T10:00:00.000Z\nToken\ntok\nTopicArn\narn:aws:sns:us-east-1:1:ses\n"
                + "Type\nSubscriptionConfirmation\n";
        m.put("SignatureVersion", "1");
        m.put("Signature", sign(toSign, "SHA1withRSA", awsKey));
        m.put("SigningCertURL", CERT_URL);

        assertThat(verifier.verifySignature(json.writeValueAsString(m))).isTrue();
    }

    @Test
    void tamperedMessageIsRejected() throws Exception {
        String genuine = signedNotification("1", CERT_URL, awsKey);
        String tampered = genuine.replace("Transient", "Permanent");

        assertThat(tampered).isNotEqualTo(genuine);
        assertThat(verifier.verifySignature(tampered)).isFalse();
    }

    @Test
    void messageSignedWithSomeoneElsesKeyIsRejected() throws Exception {
        KeyPair attacker = KeyPairGenerator.getInstance("RSA").generateKeyPair();

        assertThat(verifier.verifySignature(signedNotification("1", CERT_URL, attacker))).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://sns.us-east-1.amazonaws.com/cert.pem",
            "https://evil.example.com/cert.pem",
            "https://sns.us-east-1.amazonaws.com.evil.example/cert.pem",
            "https://evilsns.us-east-1.amazonaws.com/cert.pem",
            "https://s3.amazonaws.com/sns.us-east-1.amazonaws.com/cert.pem",
            "https://sns.us-east-1.amazonaws.com@evil.example/cert.pem",
            "https://sns.us-east-1.amazonaws.com:8443/cert.pem",
            "https://sns.us-east-1.amazonaws.com/cert.txt",
            "not a url"})
    /**
     * The message is signed with the "AWS" key: only the certificate location is wrong. Among the locations: plain
     * http, a host that isn't AWS, an AWS name used as the prefix of another host, and an AWS name put in front of an @
     * (the user-info trick).
     */
    @NullAndEmptySource
    void certificateFromAnywhereButSnsIsNeverDownloaded(String certUrl) throws Exception {
        String message = signedNotification("1", certUrl, awsKey);

        assertThat(verifier.verifySignature(message)).isFalse();
        assertThat(downloads).as("an untrusted certificate URL must not even be fetched").hasValue(0);
    }

    @Test
    void certificateIsDownloadedOncePerUrl() throws Exception {
        verifier.verifySignature(signedNotification("1", CERT_URL, awsKey));
        verifier.verifySignature(signedNotification("2", CERT_URL, awsKey));

        assertThat(downloads).hasValue(1);
    }

    @Test
    void unknownTypeOrSignatureVersionIsRejected() throws Exception {
        String message = signedNotification("1", CERT_URL, awsKey);

        assertThat(verifier.verifySignature(message.replace("\"Notification\"", "\"Other\""))).isFalse();
        assertThat(verifier.verifySignature(message.replace("\"SignatureVersion\":\"1\"", "\"SignatureVersion\":\"9\"")))
                .isFalse();
        assertThat(verifier.verifySignature("not json")).isFalse();
    }

    @Test
    void trustedUrlsAreRegionalSnsEndpoints() {
        assertThat(SnsMessageVerifier.trustedCertificateUrl(CERT_URL)).isEqualTo(URI.create(CERT_URL));
        assertThat(SnsMessageVerifier.trustedCertificateUrl(
                "https://sns.cn-north-1.amazonaws.com.cn/SimpleNotificationService-x.pem")).isNotNull();
    }

    /**
     * A bounce notification signed the way AWS documents for Notification messages. The string to sign is
     * written out by hand from the AWS docs, independently of the code under test.
     */
    private String signedNotification(String version, String certUrl, KeyPair key) throws Exception {
        String message = "{\"notificationType\":\"Bounce\",\"bounce\":{\"bounceType\":\"Transient\"}}";
        String toSign = "Message\n" + message + "\nMessageId\nid-1\nTimestamp\n2026-12-02T10:00:00.000Z\n"
                + "TopicArn\narn:aws:sns:us-east-1:1:ses\nType\nNotification\n";
        Map<String, String> m = new LinkedHashMap<>();
        m.put("Type", "Notification");
        m.put("MessageId", "id-1");
        m.put("TopicArn", "arn:aws:sns:us-east-1:1:ses");
        m.put("Message", message);
        m.put("Timestamp", "2026-12-02T10:00:00.000Z");
        m.put("SignatureVersion", version);
        m.put("Signature", sign(toSign, version.equals("2") ? "SHA256withRSA" : "SHA1withRSA", key));
        if (certUrl != null) m.put("SigningCertURL", certUrl);
        return json.writeValueAsString(m);
    }

    private static String sign(String text, String algorithm, KeyPair key) throws Exception {
        Signature s = Signature.getInstance(algorithm);
        s.initSign(key.getPrivate());
        s.update(text.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(s.sign());
    }
}
