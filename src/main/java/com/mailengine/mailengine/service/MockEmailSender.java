package com.mailengine.mailengine.service;

import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A no-op {@link EmailSender} implementation for local development and testing.
 *
 * <p>Active only when the Spring profile {@code mock-email} is set in the
 * {@code .env} file: {@code SPRING_PROFILES_ACTIVE=mock-email}.
 *
 * <p>Instead of sending real emails, it logs the email details to the console.
 * This is useful when you want to test the full send pipeline (queue, worker,
 * tracking) without needing real AWS credentials or a real inbox.
 *
 * <p>When this profile is active, {@code CompositeEmailSender} is NOT used —
 * Spring injects this bean directly instead because {@code @Primary
@Profile("mock-email")}
 * excludes the SES and SMTP senders from the context.
 */
@Slf4j
@Service
@Primary
@Profile("mock-email")
public class MockEmailSender implements EmailSender {

    /**
     * Logs email details to the console and returns a fake message ID.
     *
     * @return a fake message ID prefixed with "mock-" so you can distinguish
     *         it from real SES/SMTP message IDs in the database
     */
    @Override
    public String send(String toEmail, String fromName, String fromEmail,
                       String subject, String htmlContent, Map<String, String> headers) {
        log.info("========== MOCK EMAIL SENT ==========");
        log.info("To: {}", toEmail);
        log.info("From: {} <{}>", fromName, fromEmail);
        log.info("Subject: {}", subject);
        headers.forEach((name, value) -> log.info("{}: {}", name, value));
        log.info("HTML Length: {} characters", htmlContent.length());
        // The readable text and the links, so a developer can use what the email carries (an invite's
        // temporary password, a reset link) without a mail server. Development only: never run with
        // mock-email where real people get emails.
        log.info("Text: {}", textOf(htmlContent));
        List<String> links = linksOf(htmlContent);
        if (!links.isEmpty()) log.info("Links: {}", String.join("  ", links));
        log.info("======================================");
        // Return a unique fake message ID so the worker can store it on the queue row
        return "mock-" + UUID.randomUUID();
    }

    private static final int MAX_TEXT = 1000;
    private static final int MAX_LINKS = 5;
    private static final Pattern NON_TEXT = Pattern.compile("(?is)<(script|style|head)[^>]*>.*?</\\1>");
    private static final Pattern TAG = Pattern.compile("<[^>]+>");
    private static final Pattern HREF = Pattern.compile("(?i)href\\s*=\\s*[\"']([^\"']+)[\"']");

    static String textOf(String html) {
        String text = TAG.matcher(NON_TEXT.matcher(html).replaceAll(" ")).replaceAll(" ")
                .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
                .replaceAll("\\s+", " ").trim();
        return text.length() > MAX_TEXT ? text.substring(0, MAX_TEXT) + "..." : text;
    }

    static List<String> linksOf(String html) {
        Set<String> links = new LinkedHashSet<>();
        Matcher m = HREF.matcher(html);
        while (m.find() && links.size() < MAX_LINKS) {
            links.add(m.group(1).replace("&amp;", "&"));
        }
        return new ArrayList<>(links);
    }
}
