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
 * Resolves IP addresses to geographic locations using the MaxMind GeoLite2 City database.
 *
 * <p>When an email is opened or a link is clicked, the recipient's IP address is
 * captured from the HTTP request. This service converts that IP into a country and
 * city, which is stored on the {@link com.mailengine.mailengine.entity.TrackingEvent}
 * and later surfaced in the analytics geography chart.
 *
 * <p>The GeoLite2-City.mmdb database file must be placed in:
 * {@code src/main/resources/geoip/GeoLite2-City.mmdb}
 *
 * <p>Download it for free from:
 * <a href="https://dev.maxmind.com/geoip/geolite2-free-geolocation-data">MaxMind GeoLite2</a>
 * (requires a free account). The database is loaded once at startup and kept
 * in memory for fast lookups — no network calls at runtime.
 *
 * <p>If the database file is missing, the service logs a warning and returns
 * {@code null} for all lookups rather than crashing the application.
 */
@Slf4j
@Service
public class GeoIpService {

    /** In-memory MaxMind database reader — null if the database file is missing. */
    private DatabaseReader databaseReader;

    /**
     * Loads the GeoLite2 City database from the classpath at application startup.
     * Runs once after Spring injects all dependencies.
     */
    @PostConstruct
    public void init() {
        try {
            InputStream database = new ClassPathResource("geoip/GeoLite2-City.mmdb").getInputStream();
            this.databaseReader = new DatabaseReader.Builder(database).build();
            log.info("GeoIP database loaded successfully");
        } catch (IOException e) {
            log.error("Failed to load GeoIP database — geolocation will be unavailable.", e);
            this.databaseReader = null;
        }
    }

    /**
     * Returns the ISO 3166-1 alpha-2 country code for the given IP address.
     *
     * <p>Example: {@code "NG"} for Nigeria, {@code "US"} for United States.
     *
     * @param ipAddress the IP address string (IPv4 or IPv6)
     * @return the 2-letter country code, or {@code null} if unavailable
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
     * Returns the city name for the given IP address.
     *
     * <p>Example: {@code "Lagos"}, {@code "New York"}.
     *
     * @param ipAddress the IP address string
     * @return the city name, or {@code null} if unavailable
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
     * Returns a combined location string (e.g. {@code "Lagos, NG"}).
     * Useful for logging or display when you need both values in one call.
     *
     * @param ipAddress the IP address string
     * @return a combined location string, or {@code null} if country cannot be resolved
     */
    public String getLocationString(String ipAddress) {
        String country = getCountryCode(ipAddress);
        String city = getCity(ipAddress);
        if (country == null) return null;
        return city != null ? city + ", " + country : country;
    }
}
