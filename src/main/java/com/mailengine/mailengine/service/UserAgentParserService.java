package com.mailengine.mailengine.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import nl.basjes.parse.useragent.UserAgent;
import nl.basjes.parse.useragent.UserAgentAnalyzer;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

/**
 * Parses HTTP User-Agent strings to extract device type, operating system,
 * and email client information.
 *
 * <p>Uses the Yauaa (Yet Another User-Agent Analyser) library, which is one of
 * the most accurate open-source UA parsers. It is thread-safe and caches
 * results internally.
 *
 * <p>This data enriches {@link com.mailengine.mailengine.entity.TrackingEvent}
 * records so the analytics dashboard can show breakdowns like
 * "60% of opens came from mobile devices" or "45% used Apple Mail".
 *
 * <p>The analyzer is built once at startup ({@code @PostConstruct}) because
 * initialisation is expensive (~1 second). All subsequent calls are fast.
 */
@Slf4j
@Service
public class UserAgentParserService {

    /** Thread-safe Yauaa analyzer instance, built once at startup. */
    private UserAgentAnalyzer analyzer;

    /**
     * Initialises the Yauaa analyzer with only the fields we need.
     * Requesting fewer fields speeds up both initialisation and per-call parsing.
     */
    @PostConstruct
    public void init() {
        analyzer = UserAgentAnalyzer.newBuilder()
                .withField(UserAgent.DEVICE_CLASS)        // Desktop, Phone, Tablet, Robot
                .withField(UserAgent.OPERATING_SYSTEM_NAME) // Windows 10, iOS, Android
                .withField(UserAgent.AGENT_NAME)          // Gmail, Apple Mail, Chrome
                .withCache(10000)                         // Cache last 10k unique UA strings
                .build();
        log.info("UserAgentParserService initialized");
    }

    /**
     * Returns the device class for a User-Agent string.
     *
     * <p>Common values: {@code "Desktop"}, {@code "Phone"}, {@code "Tablet"},
     * {@code "Robot"} (for Apple Mail Privacy Protection pre-fetchers).
     *
     * @param userAgent the raw User-Agent header value
     * @return device class string, or {@code "Unknown"} if the input is blank
     */
    public String getDeviceType(String userAgent) {
        if (userAgent == null || userAgent.isEmpty()) return "Unknown";
        return analyzer.parse(userAgent).getValue(UserAgent.DEVICE_CLASS);
    }

    /**
     * Returns the operating system name for a User-Agent string.
     *
     * <p>Examples: {@code "Windows 10"}, {@code "iOS"}, {@code "Android"}.
     *
     * @param userAgent the raw User-Agent header value
     * @return OS name string, or {@code "Unknown"} if the input is blank
     */
    public String getOperatingSystem(String userAgent) {
        if (userAgent == null || userAgent.isEmpty()) return "Unknown";
        return analyzer.parse(userAgent).getValue(UserAgent.OPERATING_SYSTEM_NAME);
    }

    /**
     * Returns the email client or browser name for a User-Agent string.
     *
     * <p>Examples: {@code "Gmail"}, {@code "Apple Mail"}, {@code "Outlook"},
     * {@code "Chrome"}.
     *
     * @param userAgent the raw User-Agent header value
     * @return agent name string, or {@code "Unknown"} if the input is blank
     */
    public String getEmailClient(String userAgent) {
        if (userAgent == null || userAgent.isEmpty()) return "Unknown";
        return analyzer.parse(userAgent).getValue(UserAgent.AGENT_NAME);
    }

    /**
     * Parses all three fields at once and returns them in a map.
     * Use when you need device, OS, and client in a single call
     * to avoid parsing the same UA string three times.
     *
     * @param userAgent the raw User-Agent header value
     * @return map with keys {@code device}, {@code os}, and {@code client}
     */
    public Map<String, String> parseAll(String userAgent) {
        Map<String, String> result = new HashMap<>();
        if (userAgent == null || userAgent.isEmpty()) {
            result.put("device", "Unknown");
            result.put("os", "Unknown");
            result.put("client", "Unknown");
            return result;
        }
        UserAgent agent = analyzer.parse(userAgent);
        result.put("device", agent.getValue(UserAgent.DEVICE_CLASS));
        result.put("os",     agent.getValue(UserAgent.OPERATING_SYSTEM_NAME));
        result.put("client", agent.getValue(UserAgent.AGENT_NAME));
        return result;
    }
}
