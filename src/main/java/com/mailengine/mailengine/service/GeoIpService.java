package com.mailengine.mailengine.service;

import com.maxmind.geoip2.DatabaseReader;
import com.maxmind.geoip2.exception.GeoIp2Exception;
import com.maxmind.geoip2.model.CityResponse;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;

/**
 * Wrapper around MaxMind GeoLite2 City database.
 * Provides country, city, and location data for a given IP address.
 * The database file is loaded once at startup.
 */
@Slf4j
@Service
public class GeoIpService {

    private DatabaseReader databaseReader;

    @PostConstruct
    public void init() {
        try {
            // Load the database from classpath
            InputStream database = new ClassPathResource("geoip/GeoLite2-City.mmdb").getInputStream();
            this.databaseReader = new DatabaseReader.Builder(database).build();
            log.info("GeoIP database loaded successfully");
        } catch (IOException e) {
            log.error("Failed to load GeoIP database. Geolocation will be unavailable.", e);
            this.databaseReader = null;
        }
    }

    /**
     * Returns the ISO country code (e.g., "US", "GB") for the IP address.
     * Returns null if the database is unavailable or the IP cannot be resolved.
     */
    public String getCountryCode(String ipAddress) {
        if (databaseReader == null) return null;
        try {
            InetAddress inetAddress = InetAddress.getByName(ipAddress);
            CityResponse response = databaseReader.city(inetAddress);
            return response.getCountry().getIsoCode();
        } catch (IOException | GeoIp2Exception e) {
            log.debug("Could not resolve country for IP {}: {}", ipAddress, e.getMessage());
            return null;
        }
    }

    /**
     * Returns the city name for the IP address.
     */
    public String getCity(String ipAddress) {
        if (databaseReader == null) return null;
        try {
            InetAddress inetAddress = InetAddress.getByName(ipAddress);
            CityResponse response = databaseReader.city(inetAddress);
            return response.getCity().getName();
        } catch (IOException | GeoIp2Exception e) {
            log.debug("Could not resolve city for IP {}: {}", ipAddress, e.getMessage());
            return null;
        }
    }

    /**
     * Returns the country ISO code and city name concatenated.
     */
    public String getLocationString(String ipAddress) {
        String country = getCountryCode(ipAddress);
        String city = getCity(ipAddress);
        if (country == null) return null;
        return city != null ? city + ", " + country : country;
    }
}