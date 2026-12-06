package com.mailengine.mailengine.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Builds the public tracking URLs (served by TrackingController) that go into every campaign email. */
@Component
public class TrackingUrls {

    private final String baseUrl;

    public TrackingUrls(@Value("${app.base-url}") String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String unsubscribeUrl(String unsubToken) {
        return baseUrl + "/track/unsubscribe/" + unsubToken;
    }

    /** @param encodedUrl the original link, base64url-encoded without padding */
    public String clickUrl(String clickToken, String encodedUrl) {
        return baseUrl + "/track/click/" + clickToken + "?t=" + encodedUrl;
    }

    /** Whether the URL is one of the app's own tracking URLs (click, open or unsubscribe). */
    public boolean isTrackingUrl(String url) {
        return url.startsWith(baseUrl + "/track/");
    }

    public String pixelUrl(String pixelToken) {
        return baseUrl + "/track/open/" + pixelToken + "?cb=" + System.currentTimeMillis();
    }
}
