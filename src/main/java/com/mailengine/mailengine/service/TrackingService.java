package com.mailengine.mailengine.service;

import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.entity.Recipient;
import com.mailengine.mailengine.entity.TrackingEvent;
import com.mailengine.mailengine.entity.enums.RecipientStatus;
import com.mailengine.mailengine.repository.EmailQueueRepository;
import com.mailengine.mailengine.repository.TrackingEventRepository;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * Handles all email engagement tracking events triggered by recipient interactions.
 *
 * <p>Three types of events are processed:
 * <ul>
 *   <li><strong>Open</strong> — recipient's email client loads the invisible 1×1 tracking pixel.</li>
 *   <li><strong>Click</strong> — recipient clicks a rewritten link which passes through
 *       our redirect endpoint before reaching the original destination.</li>
 *   <li><strong>Unsubscribe</strong> — recipient clicks the unsubscribe link, marking
 *       them as unsubscribed so they never receive another email.</li>
 * </ul>
 *
 * <p>Every event is enriched with:
 * <ul>
 *   <li>The client IP address (respecting X-Forwarded-For for proxied requests)</li>
 *   <li>Country and city via {@link GeoIpService} (MaxMind GeoIP2 database, offline)</li>
 *   <li>Device type, OS, and email client via {@link UserAgentParserService} (Yauaa)</li>
 *   <li>Apple Mail proxy detection (flags artificial opens caused by iOS privacy protection)</li>
 * </ul>
 *
 * <p><strong>Keep these methods fast.</strong> They run on HTTP requests from email clients
 * which have short timeouts and may retry, causing duplicate events.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TrackingService {

    private final EmailQueueRepository emailQueueRepository;
    private final TrackingEventRepository trackingEventRepository;
    private final SuppressionService suppressionService;
    private final GeoIpService geoIpService;
    private final UserAgentParserService userAgentParserService;

    /**
     * Hard-coded bytes for a 1×1 transparent PNG pixel.
     *
     * <p>Stored as a constant so it is never read from disk on each request.
     * This is the minimal valid PNG: 1px × 1px, RGB colour mode, IDAT data for
     * a single transparent pixel, followed by the IEND chunk.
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

    // ————————————————————————————————————————————————————————————————————————
    // OPEN TRACKING
    // ————————————————————————————————————————————————————————————————————————

    /**
     * Processes an email open event and returns the tracking pixel PNG.
     *
     * <p>Called when the recipient's email client loads the invisible image embedded
     * in the email. The token identifies which queued email was opened.
     *
     * <p>Apple Mail Privacy Protection (iOS 15+) pre-fetches all images before
     * the user opens the email, inflating open rates by ~15-20%. This method
     * flags opens from Apple's proxy network ({@code isAppleProxy = true}) so they can
     * be told apart from real opens.
     *
     * @param pixelToken unique UUID identifying the queued email; embedded in the pixel URL
     * @param request    HTTP request — used to extract the client IP and User-Agent
     * @return the 1×1 transparent PNG bytes so the email client gets a valid HTTP 200
     */
    @Transactional
    public byte[] handleOpen(String pixelToken, HttpServletRequest request) {
        // Use ifPresent so we silently ignore expired or unknown tokens
        emailQueueRepository.findByPixelToken(pixelToken).ifPresent(queued -> {
            String ipAddress = clientIp(request);
            String userAgent = request.getHeader("User-Agent");
            boolean isAppleProxy = isAppleMailProxy(ipAddress);

            TrackingEvent event = new TrackingEvent();
            event.setCampaign(queued.getCampaign());
            event.setRecipient(queued.getRecipient());
            event.setEventType("open");
            event.setIpAddress(ipAddress);
            event.setUserAgent(userAgent);
            event.setIsAppleProxy(isAppleProxy);

            // Enrich with location and device data for analytics
            enrichEventWithGeoAndDevice(event, ipAddress, userAgent);

            trackingEventRepository.save(event);
            log.debug("Open tracked: campaign={}, recipient={}, appleProxy={}",
                    queued.getCampaign() != null ? queued.getCampaign().getId() : "?",
                    queued.getRecipient() != null ? queued.getRecipient().getId() : "?",
                    isAppleProxy);
        });

        // Always return the pixel — even if the token was not found — so the
        // email client gets a valid response and doesn't trigger a retry
        return TRACKING_PIXEL;
    }

    // ————————————————————————————————————————————————————————————————————————
    // CLICK TRACKING
    // ————————————————————————————————————————————————————————————————————————

    /**
     * Processes a link click event and returns the original URL to redirect to.
     *
     * <p>Every outgoing link is rewritten by
     * {@link CampaignSendingService#rewriteLinksForClickTracking} to pass through here:
     * <pre>
     *   /track/click/{clickToken}?t={base64url(originalUrl)}
     * </pre>
     * The {@code ?t=} parameter carries the original URL, base64url-encoded so it
     * survives URL encoding. This method decodes it and returns the original URL
     * so the controller can issue a 302 redirect.
     *
     * @param clickToken unique UUID identifying the queued email
     * @param request    HTTP request — used to extract the {@code ?t=} param, IP, and UA
     * @return the original URL to redirect to, or a fallback homepage URL
     */
    @Transactional
    public String handleClick(String clickToken, HttpServletRequest request) {
        EmailQueue queued = emailQueueRepository.findByClickToken(clickToken).orElse(null);

        if (queued == null) {
            log.warn("Click token not found: {}", clickToken);
            return null;
        }

        // Only redirect to a link that really is in this email. Otherwise anyone holding one tracking link
        // (or none) could use this server to redirect people anywhere (an open redirect, good for phishing),
        // and could record fake clicks.
        String encodedUrl = request.getParameter("t");
        if (encodedUrl == null || !linkIsInEmail(queued, clickToken, encodedUrl)) {
            log.warn("Click on a link that isn't in the email (click token {})", clickToken);
            return null;
        }
        String originalUrl = decodeUrl(encodedUrl);
        if (originalUrl == null) {
            return null;
        }

        String ipAddress = clientIp(request);
        String userAgent = request.getHeader("User-Agent");

        TrackingEvent event = new TrackingEvent();
        event.setCampaign(queued.getCampaign());
        event.setRecipient(queued.getRecipient());
        event.setEventType("click");
        event.setIpAddress(ipAddress);
        event.setUserAgent(userAgent);
        event.setIsAppleProxy(false);
        event.setLinkUrl(originalUrl); // Store the clicked URL for link-performance analytics

        enrichEventWithGeoAndDevice(event, ipAddress, userAgent);

        trackingEventRepository.save(event);
        log.debug("Click tracked: campaign={}, recipient={}, url={}",
                queued.getCampaign() != null ? queued.getCampaign().getId() : "?",
                queued.getRecipient() != null ? queued.getRecipient().getId() : "?",
                originalUrl);

        return originalUrl;
    }

    // ————————————————————————————————————————————————————————————————————————
    // UNSUBSCRIBE HANDLING
    // ————————————————————————————————————————————————————————————————————————

    /**
     * Marks a recipient as unsubscribed and logs the event.
     *
     * <p>Once unsubscribed, the recipient will never be included in future campaigns.
     * The {@link CampaignSendingService#collectEligibleRecipients} method filters
     * out any recipient whose status is not {@code active}.
     *
     * @param unsubToken unique UUID identifying the queued email
     * @return the company name to display on the confirmation page, or {@code null}
     *         if the token was not found
     */
    @Transactional
    public String handleUnsubscribe(String unsubToken) {
        EmailQueue queued = emailQueueRepository.findByUnsubToken(unsubToken).orElse(null);

        if (queued == null) {
            log.warn("Unsubscribe token not found: {}", unsubToken);
            return null;
        }

        // Status and suppression list both, so the address can't come back through an import or a manual add
        Recipient recipient = queued.getRecipient();
        suppressionService.optOut(recipient, queued.getToEmail(), RecipientStatus.unsubscribed, "unsubscribed");
        log.info("Recipient {} unsubscribed from campaign {}",
                recipient != null ? recipient.getId() : "?",
                queued.getCampaign() != null ? queued.getCampaign().getId() : "?");

        // Log the unsubscribe event regardless of whether the recipient was found
        TrackingEvent event = new TrackingEvent();
        event.setCampaign(queued.getCampaign());
        event.setRecipient(recipient);
        event.setEventType("unsubscribe");
        trackingEventRepository.save(event);

        // Return a generic message since Account is removed
        return "MailEngine";
    }

    // ————————————————————————————————————————————————————————————————————————
    // PRIVATE HELPERS
    // ————————————————————————————————————————————————————————————————————————

    /**
     * Populates GeoIP (country, city) and User-Agent (device, OS, email client)
     * fields on the given event using the injected service dependencies.
     *
     * @param event     the tracking event to enrich in place
     * @param ipAddress client IP address
     * @param userAgent raw User-Agent header value
     */
    private void enrichEventWithGeoAndDevice(TrackingEvent event,
                                             String ipAddress,
                                             String userAgent) {
        if (ipAddress != null && !ipAddress.isEmpty()) {
            GeoIpService.Location location = geoIpService.lookup(ipAddress);
            if (location != null) {
                event.setGeoCountry(location.countryCode());
                event.setGeoCity(location.city());
            }
        }
        if (userAgent != null && !userAgent.isEmpty()) {
            event.setDeviceType(userAgentParserService.getDeviceType(userAgent));
            event.setOs(userAgentParserService.getOperatingSystem(userAgent));
            event.setEmailClient(userAgentParserService.getEmailClient(userAgent));
        }
    }

    /**
     * The client's IP address.
     *
     * <p>Tomcat's {@code RemoteIpValve} ({@code server.forward-headers-strategy: native}) has already set it from
     * {@code X-Forwarded-For}, trusting that header only when it comes from an internal proxy. Reading the header
     * here instead would let anyone choose the IP (and so the location) that gets recorded.
     */
    private static String clientIp(HttpServletRequest request) {
        return request.getRemoteAddr();
    }

    /**
     * Whether an open came from Apple Mail Privacy Protection, which fetches every image in an email through
     * Apple's own proxies before (or without) the person opening it.
     *
     * <p>Those proxies send a generic browser User-Agent, so they are recognised by network instead: they fetch
     * from {@code 17.0.0.0/8}, which Apple owns outright. The IP comes from {@link #clientIp}, so it can't be faked
     * with a header.
     */
    static boolean isAppleMailProxy(String ip) {
        if (ip == null) return false;
        String[] octets = ip.trim().split("\\.", -1);
        if (octets.length != 4) return false;
        for (String octet : octets) {
            if (octet.isEmpty() || octet.length() > 3 || !octet.chars().allMatch(Character::isDigit)) return false;
            if (Integer.parseInt(octet) > 255) return false;
        }
        return Integer.parseInt(octets[0]) == 17;
    }

    /**
     * Decodes a base64url-encoded URL string back to its original form.
     *
     * <p>{@link CampaignSendingService} encodes original URLs using
     * {@code Base64.getUrlEncoder().withoutPadding()} before embedding them in
     * click-tracking links. This method reverses that encoding.
     *
     * @param encoded the base64url string from the {@code ?t=} query parameter
     * @return the decoded UTF-8 URL string, or {@code null} if input is null/blank/malformed
     */
    /** The sent email holds each tracked link exactly as CampaignSendingService wrote it. */
    private static boolean linkIsInEmail(EmailQueue queued, String clickToken, String encodedUrl) {
        String html = queued.getHtmlContent();
        return html != null && html.contains("/track/click/" + clickToken + "?t=" + encodedUrl + "\"");
    }

    private String decodeUrl(String encoded) {
        if (encoded == null || encoded.isBlank()) {
            return null;
        }
        try {
            byte[] decodedBytes = Base64.getUrlDecoder().decode(encoded);
            return new String(decodedBytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            log.warn("Failed to decode base64url string: {}", encoded);
            return null;
        }
    }
}