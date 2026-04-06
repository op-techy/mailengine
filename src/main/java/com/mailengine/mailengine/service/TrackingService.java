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

/**
 * Handles all tracking events triggered by recipient interactions.
 *
 * Three types of events are processed here:
 *   - Open  → recipient's email client loads the tracking pixel
 *   - Click → recipient clicks a tracked link
 *   - Unsub → recipient clicks the unsubscribe link
 *
 * These endpoints are public (no auth) and must respond as fast as possible
 * since they are hit by email clients, not browsers. Keep logic minimal.
 *
 * GeoIP and User-Agent parsing are done here to enrich tracking events
 * with location, device type, email client, and OS information.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrackingService {

    private final EmailQueueRepository emailQueueRepository;
    private final TrackingEventRepository trackingEventRepository;
    private final RecipientRepository recipientRepository;

    // The 1x1 transparent PNG bytes returned by the open tracking endpoint.
    // Hardcoded as a byte array so we never read from disk on every request.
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

    /**
     * Processes an email open event.
     * Called when the recipient's email client loads the tracking pixel.
     * Returns the 1x1 transparent PNG so the email client gets a valid image.
     *
     * @param pixelToken unique token identifying this recipient's email
     * @param request    HTTP request — used to extract IP and User-Agent
     * @return the tracking pixel bytes
     */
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

            // TODO: wire in GeoIP and Yauaa parsing once confirmed working
            // event.setGeoCountry(geoIpService.getCountry(ipAddress));
            // event.setGeoCity(geoIpService.getCity(ipAddress));
            // event.setDeviceType(userAgentParser.getDeviceType(userAgent));
            // event.setEmailClient(userAgentParser.getEmailClient(userAgent));
            // event.setOs(userAgentParser.getOs(userAgent));

            trackingEventRepository.save(event);
            log.info("Open tracked for campaign {} recipient {}",
                    queued.getCampaign() != null ? queued.getCampaign().getId() : "unknown",
                    queued.getRecipient() != null ? queued.getRecipient().getId() : "unknown");
        });

        return TRACKING_PIXEL;
    }

    /**
     * Processes a link click event.
     * Called when the recipient clicks a tracked link.
     * Returns the original URL so the controller can redirect to it.
     *
     * @param clickToken unique token identifying which link was clicked
     * @param request    HTTP request — used to extract IP and User-Agent
     * @return the original URL to redirect to, or null if token not found
     */
    @Transactional
    public String handleClick(String clickToken, HttpServletRequest request) {
        EmailQueue queued = emailQueueRepository.findByClickToken(clickToken)
                .orElse(null);

        if (queued == null) {
            log.warn("Click token not found: {}", clickToken);
            return null;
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

        trackingEventRepository.save(event);
        log.info("Click tracked for campaign {} recipient {}",
                queued.getCampaign() != null ? queued.getCampaign().getId() : "unknown",
                queued.getRecipient() != null ? queued.getRecipient().getId() : "unknown");

        // TODO: replace with actual original URL once send pipeline stores it per link
        return "https://mailengine.com";
    }

    /**
     * Processes an unsubscribe request.
     * Marks the recipient as unsubscribed so they are never emailed again.
     * Called when the recipient clicks the unsubscribe link in an email.
     *
     * @param unsubToken unique token identifying the recipient
     * @return the company name to display on the confirmation page
     */
    @Transactional
    public String handleUnsubscribe(String unsubToken) {
        EmailQueue queued = emailQueueRepository.findByUnsubToken(unsubToken)
                .orElse(null);

        if (queued == null) {
            log.warn("Unsub token not found: {}", unsubToken);
            return null;
        }

        // Guard: only update status if recipient exists on this queue row
        Recipient recipient = queued.getRecipient();
        if (recipient != null) {
            recipient.setStatus(RecipientStatus.unsubscribed);
            recipientRepository.save(recipient);
        }

        // Log the unsubscribe event for analytics regardless of recipient being null
        TrackingEvent event = new TrackingEvent();
        event.setCampaign(queued.getCampaign());
        event.setRecipient(recipient);
        event.setEventType("unsubscribe");
        trackingEventRepository.save(event);

        log.info("Recipient {} unsubscribed from campaign {}",
                recipient != null ? recipient.getId() : "unknown",
                queued.getCampaign() != null ? queued.getCampaign().getId() : "unknown");

        // Return account company name to display on the confirmation page.
        // Falls back to null if campaign or account is missing — controller handles this.
        if (queued.getCampaign() != null && queued.getCampaign().getAccount() != null) {
            return queued.getCampaign().getAccount().getCompanyName();
        }
        return null;
    }

    // ── Private helpers ────────────────────────────────────────────────────────

    /**
     * Extracts the real client IP address from the request.
     * Checks X-Forwarded-For first since requests may come through a proxy or CDN.
     * Falls back to getRemoteAddr() if no forwarded header is present.
     */
    private String extractIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isEmpty()) {
            // X-Forwarded-For can contain a chain of IPs — the first one is the real client
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    /**
     * Detects whether the open event came from Apple Mail's image pre-fetcher.
     * Apple Mail Privacy Protection pre-loads all images automatically, which
     * inflates open rates by 15-20%. We flag these so analytics can show
     * both raw and adjusted open rates.
     */
    private boolean isAppleMailProxy(String userAgent) {
        if (userAgent == null) return false;
        return userAgent.contains("Apple") && userAgent.contains("Mail");
    }
}