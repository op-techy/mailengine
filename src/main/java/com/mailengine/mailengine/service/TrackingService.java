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

/**
 * Handles all tracking events triggered by recipient interactions.
 * <p>
 * Think of this service as the "flight recorder" for every email sent.
 * It captures three types of signals from the recipient's side:
 * - Open  : the email client loaded the invisible 1x1 image (like a read receipt)
 * - Click : the recipient clicked a link inside the email
 * - Unsub : the recipient clicked the unsubscribe link
 * <p>
 * These endpoints are public (no auth) and must be as fast as a drive‑thru.
 * Email clients time out quickly and may retry, so we avoid heavy processing.
 * <p>
 * Future work: GeoIP (MaxMind) and Yauaa (User‑Agent parsing) will be wired
 * in to enrich each event with location and device data.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrackingService {

    private final EmailQueueRepository emailQueueRepository;
    private final TrackingEventRepository trackingEventRepository;
    private final RecipientRepository recipientRepository;

    /**
     * A real 1x1 transparent PNG, hardcoded as a byte array.
     * We never read from disk – this keeps the open endpoint lightning fast.
     * Email clients expect a valid image; we give them exactly that.
     */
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

    /**
     * Processes an email open event.
     * <p>
     * Analogy: When you open a physical letter, the sender doesn't know.
     * But here, the email contains an invisible 1x1 image that phones home.
     * <p>
     * This method is called when the recipient's email client loads that image.
     * It returns the actual PNG bytes so the client gets a valid response.
     *
     * @param pixelToken unique token identifying this specific email to this specific recipient
     * @param request    HTTP request – used to extract IP and User‑Agent
     * @return the tracking pixel bytes (always the same 1x1 PNG)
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

            // TODO: Wire in GeoIP and Yauaa when those dependencies are added
            // event.setGeoCountry(geoIpService.getCountry(ipAddress));
            // event.setGeoCity(geoIpService.getCity(ipAddress));
            // event.setDeviceType(userAgentParser.getDeviceType(userAgent));
            // event.setEmailClient(userAgentParser.getEmailClient(userAgent));
            // event.setOs(userAgentParser.getOs(userAgent));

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

    /**
     * Processes a link click event.
     * <p>
     * Every link in the email is rewritten to point to our tracking endpoint
     * with two pieces of information in the URL:
     * <pre>
     *   /track/click/{clickToken}?t={base64url(originalUrl)}
     * </pre>
     * The {@code clickToken} tells us *who* clicked. The {@code t} parameter tells us *where* they wanted to go.
     * <p>
     * This method decodes the original URL and returns it so the controller can issue a 302 redirect.
     * The recipient never notices the detour – it's like a silent tour guide.
     *
     * @param clickToken unique token identifying this recipient's email
     * @param request    HTTP request – used to extract IP, User‑Agent, and the {@code t} query param
     * @return the original URL to redirect to, or null if the token is invalid or missing
     */
    @Transactional
    public String handleClick(String clickToken, HttpServletRequest request) {
        EmailQueue queued = emailQueueRepository.findByClickToken(clickToken).orElse(null);

        if (queued == null) {
            log.warn("Click token not found: {}", clickToken);
            return null;
        }

        // Extract the base64-encoded original URL from the query string
        String encodedUrl = request.getParameter("t");
        String originalUrl = decodeUrl(encodedUrl);

        // If decoding fails, we still log the click but redirect to a safe fallback
        if (originalUrl == null) {
            log.warn("Missing or invalid 't' parameter for click token: {}", clickToken);
            originalUrl = "https://mailengine.com";  // fallback homepage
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
        // TODO: store the clicked URL in the event once a field exists (e.g., setClickedUrl(originalUrl))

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

    /**
     * Processes an unsubscribe request.
     * <p>
     * Every email contains a unique unsubscribe link. When clicked, we mark the
     * recipient as {@code unsubscribed} so they are permanently excluded from future sends.
     * <p>
     * Returns the sender's company name to personalise the confirmation page.
     *
     * @param unsubToken unique token identifying the recipient
     * @return the company name (or null if not found) to display on the confirmation page
     */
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

        // Return the account's company name to show in the HTML confirmation page
        if (queued.getCampaign() != null && queued.getCampaign().getAccount() != null) {
            return queued.getCampaign().getAccount().getCompanyName();
        }
        return null;
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // PRIVATE HELPERS
    // ─────────────────────────────────────────────────────────────────────────────

    /**
     * Extracts the real client IP address, respecting the {@code X-Forwarded-For} header.
     * This is essential when the app sits behind a load balancer or CDN.
     */
    private String extractIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isEmpty()) {
            // The first IP in the chain is the original client
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    /**
     * Detects whether the request comes from Apple Mail's privacy proxy.
     * Apple Mail Privacy Protection pre-fetches all images, artificially inflating
     * open rates by 15‑20%. We flag these events so analytics can show adjusted metrics.
     */
    private boolean isAppleMailProxy(String userAgent) {
        if (userAgent == null) return false;
        return userAgent.contains("Apple") && userAgent.contains("Mail");
    }

    /**
     * Decodes a base64url-encoded string back to its original UTF‑8 form.
     * The encoding is done by {@link CampaignSendingService#rewriteLinksForClickTracking}.
     *
     * @param encoded the base64url string (may be null or malformed)
     * @return the decoded URL, or null if decoding fails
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