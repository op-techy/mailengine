package com.mailengine.mailengine.controller;

import com.mailengine.mailengine.service.TrackingService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Handles all public tracking endpoints embedded in outgoing emails.
 *
 * <p>Base path: {@code /track}
 * <p><strong>Auth: NONE</strong> — these endpoints are hit by email clients (not browsers)
 * and must be in the permit-all list in
 * {@link com.mailengine.mailengine.security.SecurityConfig}.
 *
 * <p>Three endpoints:
 * <ul>
 *   <li>{@code GET /track/open/{pixelToken}}  — logs open event, returns 1×1 PNG</li>
 *   <li>{@code GET /track/click/{clickToken}} — logs click event, 302-redirects to original URL</li>
 *   <li>{@code GET /track/unsubscribe/{unsubToken}} — marks recipient unsubscribed, shows confirmation HTML</li>
 * </ul>
 *
 * <p>Keep these endpoints as lean as possible. Email clients time out quickly
 * and may retry the request, causing duplicate events. All heavy processing
 * (GeoIP, User-Agent parsing) happens synchronously in
 * {@link com.mailengine.mailengine.service.TrackingService} but is designed to be fast.
 */
@RestController
@RequestMapping("/track")
@RequiredArgsConstructor
public class TrackingController {

    private final TrackingService trackingService;

    /**
     * Open-tracking pixel endpoint.
     *
     * <p>Every outgoing email contains an invisible 1×1 image tag:
     * <pre>
     *   &lt;img src="https://api.yourapp.com/track/open/{pixelToken}"
     *        style="display:none;" /&gt;
     * </pre>
     * When the recipient's email client loads the image, this endpoint fires,
     * logs the open event (with GeoIP + User-Agent), and returns the actual
     * PNG bytes so the email client gets a valid HTTP 200 response.
     *
     * <p>GET /track/open/{pixelToken}
     *
     * @param pixelToken the unique token identifying this recipient's queued email
     * @param request    HTTP request — used to extract IP and User-Agent headers
     * @return a 1×1 transparent PNG image
     */
    @GetMapping("/open/{pixelToken}")
    public ResponseEntity<byte[]> trackOpen(
            @PathVariable String pixelToken,
            HttpServletRequest request
    ) {
        byte[] pixel = trackingService.handleOpen(pixelToken, request);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .body(pixel);
    }

    /**
     * Click-tracking redirect endpoint.
     *
     * <p>Every link in outgoing emails is rewritten to pass through here first:
     * <pre>
     *   href="https://api.yourapp.com/track/click/{clickToken}?t={base64EncodedOriginalUrl}"
     * </pre>
     * When the recipient clicks a link, this endpoint logs the event and
     * immediately 302-redirects to the original URL. The recipient never sees
     * the redirect; they land directly on the destination.
     *
     * <p>The original URL is base64url-encoded in the {@code ?t=} query parameter
     * because it may contain characters that would break a path segment.
     *
     * <p>GET /track/click/{clickToken}
     *
     * @param clickToken the unique token identifying this recipient's queued email
     * @param request    HTTP request — used to read the {@code ?t=} param, IP, and User-Agent
     * @return 302 redirect to the original URL, or to the homepage if the token is unknown
     */
    @GetMapping("/click/{clickToken}")
    public ResponseEntity<Void> trackClick(
            @PathVariable String clickToken,
            HttpServletRequest request
    ) {
        String originalUrl = trackingService.handleClick(clickToken, request);

        if (originalUrl == null) {
            // Token not found — redirect to homepage rather than returning a 404
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header("Location", "https://mailengine.com")
                    .build();
        }

        // 302 Found — browser follows the Location header automatically
        return ResponseEntity.status(HttpStatus.FOUND)
                .header("Location", originalUrl)
                .build();
    }

    /**
     * Unsubscribe endpoint — marks recipient as unsubscribed and shows a confirmation page.
     *
     * <p>Every outgoing email includes an unsubscribe link:
     * <pre>
     *   &lt;a href="https://api.yourapp.com/track/unsubscribe/{unsubToken}"&gt;Unsubscribe&lt;/a&gt;
     * </pre>
     * When clicked, the recipient's status is set to UNSUBSCRIBED in the database
     * and a simple server-rendered HTML confirmation page is returned.
     * No React or frontend framework is needed for this page.
     *
     * <p>GET /track/unsubscribe/{unsubToken}
     *
     * @param unsubToken the unique token identifying this recipient's queued email
     * @return a plain HTML confirmation page
     */
    @GetMapping(value = "/unsubscribe/{unsubToken}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> trackUnsubscribe(@PathVariable String unsubToken) {
        String companyName = trackingService.handleUnsubscribe(unsubToken);

        // Fall back to a generic phrase if the company name cannot be resolved
        if (companyName == null) {
            companyName = "this mailing list";
        }

        // Minimal, responsive confirmation HTML — no external dependencies
        String html = """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>Unsubscribed</title>
                    <style>
                        body {
                            font-family: -apple-system, BlinkMacSystemFont, 'Segoe UI', sans-serif;
                            display: flex;
                            justify-content: center;
                            align-items: center;
                            min-height: 100vh;
                            margin: 0;
                            background: #f9fafb;
                        }
                        .card {
                            text-align: center;
                            padding: 48px;
                            background: white;
                            border-radius: 12px;
                            box-shadow: 0 1px 3px rgba(0,0,0,0.1);
                            max-width: 480px;
                        }
                        h1 { color: #111827; font-size: 24px; margin-bottom: 12px; }
                        p  { color: #6b7280; font-size: 16px; line-height: 1.6; }
                    </style>
                </head>
                <body>
                    <div class="card">
                        <h1>You have been unsubscribed</h1>
                        <p>You will no longer receive emails from <strong>%s</strong>.</p>
                    </div>
                </body>
                </html>
                """.formatted(companyName);

        return ResponseEntity.ok(html);
    }
}
