package com.mailengine.mailengine.service;

import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.entity.Recipient;
import com.mailengine.mailengine.entity.TrackingEvent;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.repository.EmailQueueRepository;
import com.mailengine.mailengine.repository.RecipientRepository;
import com.mailengine.mailengine.repository.TrackingEventRepository;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

@Slf4j
@Service
@RequiredArgsConstructor
public class TrackingService {

    private final EmailQueueRepository emailQueueRepository;
    private final TrackingEventRepository trackingEventRepository;
    private final RecipientRepository recipientRepository;

    // BE‑4 additions
    private final GeoIpService geoIpService;
    private final UserAgentParserService userAgentParserService;

    private static final byte[] TRACKING_PIXEL = new byte[]{
            (byte)0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x02, 0x00, 0x00, 0x00, (byte)0x90, 0x77, 0x53,
            (byte)0xDE, 0x00, 0x00, 0x00, 0x0C, 0x49, 0x44, 0x41,
            0x54, 0x08, (byte)0xD7, 0x63, (byte)0xF8, (byte)0xCF,
            (byte)0xC0, 0x00, 0x00, 0x00, 0x02, 0x00, 0x01,
            (byte)0xE2, 0x21, (byte)0xBC, 0x33, 0x00, 0x00, 0x00,
            0x00, 0x49, 0x45, 0x4E, 0x44, (byte)0xAE, 0x42, 0x60,
            (byte)0x82
    };

    // ─────────────────────────────────────────────────────────────────────────────
    // OPEN TRACKING
    // ─────────────────────────────────────────────────────────────────────────────

    @Transactional
    public byte[] handleOpen(String pixelToken, HttpServletRequest request) {
        emailQueueRepository.findByPixelToken(pixelToken).ifPresent(queued -> {
            String ipAddress = extractIp(request);
            String userAgent = request.getHeader("User-Agent");
            boolean isAppleProxy = isAppleMailProxy(userAgent);

            TrackingEvent event = new TrackingEvent();
            event.setCampaign(queued.getCampaign());
            event.setRecipient(queued.getRecipient());
            event.setEventType("open");
            event.setIpAddress(ipAddress);
            event.setUserAgent(userAgent);
            event.setIsAppleProxy(isAppleProxy);

            // Enrich with GeoIP and User‑Agent data
            enrichEventWithGeoAndDevice(event, ipAddress, userAgent);

            trackingEventRepository.save(event);
            log.debug("Open tracked: campaign={}, recipient={}",
                    queued.getCampaign() != null ? queued.getCampaign().getId() : "?",
                    queued.getRecipient() != null ? queued.getRecipient().getId() : "?");
        });

        return TRACKING_PIXEL;
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // CLICK TRACKING
    // ─────────────────────────────────────────────────────────────────────────────

    @Transactional
    public String handleClick(String clickToken, HttpServletRequest request) {
        EmailQueue queued = emailQueueRepository.findByClickToken(clickToken).orElse(null);

        if (queued == null) {
            log.warn("Click token not found: {}", clickToken);
            return null;
        }

        String encodedUrl = request.getParameter("t");
        String originalUrl = decodeUrl(encodedUrl);

        if (originalUrl == null) {
            log.warn("Missing or invalid 't' parameter for click token: {}", clickToken);
            originalUrl = "https://mailengine.com";
        }

        String ipAddress = extractIp(request);
        String userAgent = request.getHeader("User-Agent");

        TrackingEvent event = new TrackingEvent();
        event.setCampaign(queued.getCampaign());
        event.setRecipient(queued.getRecipient());
        event.setEventType("click");
        event.setIpAddress(ipAddress);
        event.setUserAgent(userAgent);
        event.setIsAppleProxy(false);
        event.setLinkUrl(originalUrl); // Store the clicked URL

        enrichEventWithGeoAndDevice(event, ipAddress, userAgent);

        trackingEventRepository.save(event);
        log.debug("Click tracked: campaign={}, recipient={}, url={}",
                queued.getCampaign() != null ? queued.getCampaign().getId() : "?",
                queued.getRecipient() != null ? queued.getRecipient().getId() : "?",
                originalUrl);

        return originalUrl;
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // UNSUBSCRIBE HANDLING
    // ─────────────────────────────────────────────────────────────────────────────

    @Transactional
    public String handleUnsubscribe(String unsubToken) {
        EmailQueue queued = emailQueueRepository.findByUnsubToken(unsubToken).orElse(null);

        if (queued == null) {
            log.warn("Unsubscribe token not found: {}", unsubToken);
            return null;
        }

        Recipient recipient = queued.getRecipient();
        if (recipient != null) {
            recipient.setStatus(RecipientStatus.unsubscribed);
            recipientRepository.save(recipient);
            log.info("Recipient {} unsubscribed", recipient.getId());
        }

        TrackingEvent event = new TrackingEvent();
        event.setCampaign(queued.getCampaign());
        event.setRecipient(recipient);
        event.setEventType("unsubscribe");
        trackingEventRepository.save(event);

        if (queued.getCampaign() != null && queued.getCampaign().getAccount() != null) {
            return queued.getCampaign().getAccount().getCompanyName();
        }
        return null;
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // ENRICHMENT HELPERS
    // ─────────────────────────────────────────────────────────────────────────────

    /**
     * Populates geo and device fields on the TrackingEvent using GeoIpService and UserAgentParserService.
     */
    private void enrichEventWithGeoAndDevice(TrackingEvent event, String ipAddress, String userAgent) {
        if (ipAddress != null && !ipAddress.isEmpty()) {
            event.setGeoCountry(geoIpService.getCountryCode(ipAddress));
            event.setGeoCity(geoIpService.getCity(ipAddress));
        }
        if (userAgent != null && !userAgent.isEmpty()) {
            event.setDeviceType(userAgentParserService.getDeviceType(userAgent));
            event.setOs(userAgentParserService.getOperatingSystem(userAgent));
            event.setEmailClient(userAgentParserService.getEmailClient(userAgent));
        }
    }

    /**
     * Extracts the real client IP address, respecting X-Forwarded-For.
     */
    private String extractIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isEmpty()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    /**
     * Detects Apple Mail Privacy Protection.
     */
    private boolean isAppleMailProxy(String userAgent) {
        if (userAgent == null) return false;
        return userAgent.contains("Apple") && userAgent.contains("Mail");
    }

    /**
     * Decodes base64url string to original UTF‑8.
     */
    private String decodeUrl(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return null;
        }
        try {
            byte[] decodedBytes = Base64.getUrlDecoder().decode(encoded);
            return new String(decodedBytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            log.warn("Failed to decode base64url string: {}", encoded, e);
            return null;
        }
    }
}