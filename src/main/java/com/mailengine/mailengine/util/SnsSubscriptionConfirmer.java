package com.mailengine.mailengine.util;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Confirms an SNS subscription to /webhooks/ses by visiting the {@code SubscribeURL} of its
 * {@code SubscriptionConfirmation} message. SNS sends no bounce or complaint until that is done.
 *
 * <p>Only a URL that really is SNS's own confirmation endpoint is visited: https, an {@code sns.<region>.amazonaws.com}
 * host and the {@code ConfirmSubscription} action. The message's signature and topic are checked before this runs,
 * but the URL is checked as well, so the server can never be made to call anywhere else.
 */
@Slf4j
@Component
public class SnsSubscriptionConfirmer {

    private static final Pattern SNS_HOST = Pattern.compile("^sns\\.[a-z0-9-]+\\.amazonaws\\.com(\\.cn)?$");

    /** Visits the URL and returns the HTTP status. */
    private final Function<URI, Integer> visitor;

    public SnsSubscriptionConfirmer() {
        this(SnsSubscriptionConfirmer::visit);
    }

    /** For tests: visit without network access. */
    SnsSubscriptionConfirmer(Function<URI, Integer> visitor) {
        this.visitor = visitor;
    }

    /** @return {@code true} if SNS accepted the confirmation */
    public boolean confirm(String subscribeUrl) {
        URI uri = trustedSubscribeUrl(subscribeUrl);
        if (uri == null) {
            log.warn("Not confirming SNS subscription: untrusted SubscribeURL {}", subscribeUrl);
            return false;
        }
        try {
            int status = visitor.apply(uri);
            if (status == 200) {
                log.info("SNS subscription confirmed");
                return true;
            }
            log.warn("SNS subscription confirmation answered HTTP {}", status);
        } catch (RuntimeException e) {
            log.warn("SNS subscription confirmation failed: {}", e.getMessage());
        }
        return false;
    }

    /** Returns the URL if it is SNS's https ConfirmSubscription endpoint, otherwise {@code null}. */
    static URI trustedSubscribeUrl(String url) {
        if (url == null || url.isBlank()) return null;
        try {
            URI uri = URI.create(url);
            boolean trusted = "https".equals(uri.getScheme())
                    && uri.getHost() != null && SNS_HOST.matcher(uri.getHost()).matches()
                    && uri.getPort() == -1
                    && uri.getRawUserInfo() == null
                    && uri.getRawQuery() != null && uri.getRawQuery().startsWith("Action=ConfirmSubscription&");
            return trusted ? uri : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static int visit(URI uri) {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).GET().build();
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }
}
