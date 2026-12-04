package com.mailengine.mailengine.controller;

import com.mailengine.mailengine.service.TrackingService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.util.HtmlUtils;

import java.util.regex.Pattern;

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
 *   <li>{@code GET /track/unsubscribe/{unsubToken}} — confirmation page; {@code POST} (its button, or one-click
 *       from the mail provider) unsubscribes</li>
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
     * @return 302 redirect to the original URL, or 404 if the token is unknown or the link isn't in that email
     */
    @GetMapping("/click/{clickToken}")
    public ResponseEntity<Void> trackClick(
            @PathVariable String clickToken,
            HttpServletRequest request
    ) {
        String originalUrl = trackingService.handleClick(clickToken, request);

        if (originalUrl == null) {
            // Unknown token, or a link that isn't in that email: never redirect somewhere we didn't send
            return ResponseEntity.notFound().build();
        }

        // 302 Found — browser follows the Location header automatically
        return ResponseEntity.status(HttpStatus.FOUND)
                .header("Location", originalUrl)
                .build();
    }

    /**
     * Unsubscribe link in the email footer: shows a confirmation page and changes nothing.
     *
     * <p>A GET must not unsubscribe: link scanners (Outlook Safe Links, Mimecast and others) open every link
     * in an email, which would unsubscribe people who never clicked. The page's button POSTs to the same URL.
     *
     * <p>GET /track/unsubscribe/{unsubToken}
     */
    @GetMapping(value = "/unsubscribe/{unsubToken}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> confirmUnsubscribe(@PathVariable String unsubToken) {
        // The token is a UUID; anything else is dropped so it can't reach the HTML
        String action = UNSUB_TOKEN.matcher(unsubToken).matches() ? unsubToken : "";
        return ResponseEntity.ok(page("Unsubscribe?",
                "<p>Click below to stop receiving these emails.</p>"
                        + "<form method=\"post\" action=\"" + action + "\">"
                        + "<button type=\"submit\">Unsubscribe</button></form>"));
    }

    /**
     * Unsubscribes the recipient. Called by the confirmation page's button, and by mail providers' one-click
     * unsubscribe (RFC 8058: the email's {@code List-Unsubscribe-Post} header; the body,
     * {@code List-Unsubscribe=One-Click}, is not needed).
     *
     * <p>POST /track/unsubscribe/{unsubToken}
     */
    @PostMapping(value = "/unsubscribe/{unsubToken}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> unsubscribe(@PathVariable String unsubToken) {
        String companyName = trackingService.handleUnsubscribe(unsubToken);
        if (companyName == null) {
            companyName = "this mailing list";
        }
        return ResponseEntity.ok(page("You have been unsubscribed",
                "<p>You will no longer receive emails from <strong>" + HtmlUtils.htmlEscape(companyName)
                        + "</strong>.</p>"));
    }

    private static final Pattern UNSUB_TOKEN = Pattern.compile("[0-9a-fA-F-]{36}");

    /** Minimal, responsive page with no external dependencies. */
    private static String page(String heading, String bodyHtml) {
        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                    <meta charset="UTF-8">
                    <meta name="viewport" content="width=device-width, initial-scale=1.0">
                    <title>%s</title>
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
                        button {
                            font-size: 16px; padding: 10px 24px; border: 0; border-radius: 8px;
                            background: #111827; color: white; cursor: pointer;
                        }
                    </style>
                </head>
                <body>
                    <div class="card">
                        <h1>%s</h1>
                        %s
                    </div>
                </body>
                </html>
                """.formatted(heading, heading, bodyHtml);
    }
}
