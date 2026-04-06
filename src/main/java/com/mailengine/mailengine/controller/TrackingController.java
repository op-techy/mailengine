package com.mailengine.mailengine.controller;

import com.mailengine.mailengine.service.TrackingService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * Handles all public tracking endpoints.
 * These endpoints are hit by email clients and link redirects — NOT browsers.
 *
 * Base path: /track
 * Auth: NONE — these must be publicly accessible with no security filter.
 *       Add them to the permit-all list in SecurityConfig.
 *
 * Three endpoints:
 *   GET /track/open/{pixelToken}        → logs open event, returns 1x1 PNG
 *   GET /track/click/{clickToken}       → logs click event, redirects to original URL
 *   GET /track/unsubscribe/{unsubToken} → marks recipient unsubscribed, shows confirmation
 *
 * Keep these endpoints as lean as possible — email clients time out quickly
 * and may retry if the response is slow, causing duplicate events.
 */
@RestController
@RequestMapping("/track")
@RequiredArgsConstructor
public class TrackingController {

    private final TrackingService trackingService;

    /**
     * Open tracking endpoint.
     * Embedded in every outgoing email as a 1x1 invisible image:
     * <img src="https://api.yourapp.com/track/open/{pixelToken}">
     *
     * When the recipient's email client loads the image, this endpoint fires.
     * Returns the actual PNG bytes so the email client gets a valid response.
     *
     * GET /track/open/{pixelToken}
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
     * Click tracking endpoint.
     * Every link in outgoing emails is rewritten to pass through here:
     * <a href="https://api.yourapp.com/track/click/{clickToken}">
     *
     * When clicked, we log the event and immediately redirect (302) to the
     * original URL. The recipient never notices the redirect.
     *
     * GET /track/click/{clickToken}
     */
    @GetMapping("/click/{clickToken}")
    public ResponseEntity<Void> trackClick(
            @PathVariable String clickToken,
            HttpServletRequest request
    ) {
        String originalUrl = trackingService.handleClick(clickToken, request);

        if (originalUrl == null) {
            // Token not found — redirect to homepage rather than showing an error
            return ResponseEntity.status(HttpStatus.FOUND)
                    .header("Location", "https://mailengine.com")
                    .build();
        }

        // 302 redirect to the original URL
        return ResponseEntity.status(HttpStatus.FOUND)
                .header("Location", originalUrl)
                .build();
    }

    /**
     * Unsubscribe endpoint.
     * Embedded in every outgoing email as the unsubscribe link:
     * <a href="https://api.yourapp.com/track/unsubscribe/{unsubToken}">Unsubscribe</a>
     *
     * When clicked, the recipient is marked as unsubscribed and shown a
     * confirmation page. Returns plain HTML — no React needed for this page.
     *
     * GET /track/unsubscribe/{unsubToken}
     */
    @GetMapping(value = "/unsubscribe/{unsubToken}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> trackUnsubscribe(@PathVariable String unsubToken) {
        String companyName = trackingService.handleUnsubscribe(unsubToken);

        if (companyName == null) {
            companyName = "this mailing list";
        }

        // Simple server-rendered HTML confirmation page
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