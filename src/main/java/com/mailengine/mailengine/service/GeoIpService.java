package com.mailengine.mailengine.service;

import io.ipinfo.api.IPinfo;
import io.ipinfo.api.model.IPResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Service for geolocation lookups using the IPinfo API.
 * This replaces the in-memory MaxMind GeoIP database to significantly
 * reduce memory footprint.
 */
@Service
public class GeoIpService {

    private static final Logger log = LoggerFactory.getLogger(GeoIpService.class);

    private final IPinfo ipInfo;

    /**
     * Initializes the IPinfo client with the API token from configuration.
     *
     * @param token IPinfo API token (injected from application.yaml)
     */
    public GeoIpService(@Value("${ipinfo.token:}") String token) {
        if (token == null || token.isBlank()) {
            this.ipInfo = null;
            log.info("IPINFO_TOKEN not set: tracking events are stored without country/city");
        } else {
            this.ipInfo = new IPinfo.Builder()
                    .setToken(token)
                    .build();
            log.info("GeoIpService initialized with IPinfo API (no local database)");
        }
    }

    /**
     * Looks up geolocation information for a given IP address.
     *
     * @param ipAddress the IP address to look up (e.g., "8.8.8.8")
     * @return IPResponse containing city, country, coordinates, etc., or null if lookup fails
     */
    public IPResponse lookup(String ipAddress) {
        if (ipInfo == null) return null;
        try {
            return ipInfo.lookupIP(ipAddress);
        } catch (Exception e) {
            log.error("Failed to lookup IP address {}: {}", ipAddress, e.getMessage());
            return null;
        }
    }
}