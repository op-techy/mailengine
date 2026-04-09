package com.mailengine.mailengine.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import nl.basjes.parse.useragent.UserAgent;
import nl.basjes.parse.useragent.UserAgentAnalyzer;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

/**
 * Parses User-Agent strings using Yauaa to extract device, OS, and email client information.
 * The analyzer is thread-safe and caches results internally.
 */
@Slf4j
@Service
public class UserAgentParserService {

    private UserAgentAnalyzer analyzer;

    @PostConstruct
    public void init() {
        // Build analyzer with only the fields we need
        analyzer = UserAgentAnalyzer.newBuilder()
                .withField(UserAgent.DEVICE_CLASS)
                .withField(UserAgent.OPERATING_SYSTEM_NAME)
                .withField(UserAgent.AGENT_NAME)
                .withCache(10000)
                .build();
        log.info("UserAgentParserService initialized");
    }

    /**
     * Returns the device type (e.g., "Phone", "Tablet", "Desktop").
     */
    public String getDeviceType(String userAgent) {
        if (userAgent == null || userAgent.isEmpty()) return "Unknown";
        UserAgent agent = analyzer.parse(userAgent);
        return agent.getValue(UserAgent.DEVICE_CLASS);
    }

    /**
     * Returns the operating system name (e.g., "Windows 10", "iOS").
     */
    public String getOperatingSystem(String userAgent) {
        if (userAgent == null || userAgent.isEmpty()) return "Unknown";
        UserAgent agent = analyzer.parse(userAgent);
        return agent.getValue(UserAgent.OPERATING_SYSTEM_NAME);
    }

    /**
     * Returns the email client name (e.g., "Gmail", "Apple Mail", "Outlook").
     * Yauaa's AGENT_NAME field gives us this for email clients as well.
     */
    public String getEmailClient(String userAgent) {
        if (userAgent == null || userAgent.isEmpty()) return "Unknown";
        UserAgent agent = analyzer.parse(userAgent);
        return agent.getValue(UserAgent.AGENT_NAME);
    }

    /**
     * Returns a map containing device, os, and client.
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
        result.put("os", agent.getValue(UserAgent.OPERATING_SYSTEM_NAME));
        result.put("client", agent.getValue(UserAgent.AGENT_NAME));
        return result;
    }
}