package com.mailengine.mailengine.service;

import com.maxmind.db.CHMCache;
import com.maxmind.geoip2.DatabaseReader;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.util.regex.Pattern;

/**
 * Country and city of an IP address, for open and click events: an offline lookup in a MaxMind GeoLite2 /
 * GeoIP2 database file ({@code GEOIP_DATABASE_PATH}). No network call per event and no per-lookup cost.
 *
 * <p>Optional: without the file, lookups return null and events are stored without a location. A City
 * database gives country and city; a Country database gives the country only. MaxMind publishes updates
 * regularly (their {@code geoipupdate} tool fetches them); restart the app to load a new file.
 */
@Slf4j
@Service
public class GeoIpService implements DisposableBean {

    /** ISO country code (e.g. "NG") and city name, either of which may be null. */
    public record Location(String countryCode, String city) {
    }

    /** Only IP literals: InetAddress.getByName would otherwise resolve a host name over DNS. */
    private static final Pattern IP_LITERAL = Pattern.compile("[0-9A-Fa-f:.]+");
    /** Length of {@code tracking_events.geo_city}. */
    private static final int MAX_CITY = 100;

    private final DatabaseReader reader;
    private final boolean hasCities;

    @Autowired
    public GeoIpService(@Value("${app.geoip.database-path:}") String databasePath) {
        this(open(databasePath));
    }

    GeoIpService(DatabaseReader reader) {
        this.reader = reader;
        this.hasCities = reader != null && reader.getMetadata().getDatabaseType().contains("City");
    }

    private static DatabaseReader open(String path) {
        if (path == null || path.isBlank()) {
            log.info("GEOIP_DATABASE_PATH not set: tracking events are stored without country/city");
            return null;
        }
        File file = new File(path.trim());
        if (!file.isFile()) {
            log.warn("GeoIP database {} not found: tracking events are stored without country/city", file);
            return null;
        }
        try {
            DatabaseReader reader = new DatabaseReader.Builder(file).withCache(new CHMCache()).build();
            log.info("GeoIP lookups from {} ({}, built {})", file, reader.getMetadata().getDatabaseType(),
                    reader.getMetadata().getBuildDate());
            return reader;
        } catch (IOException | RuntimeException e) {
            log.warn("GeoIP database {} could not be read ({}): tracking events are stored without country/city",
                    file, e.getMessage());
            return null;
        }
    }

    /**
     * The location of {@code ipAddress}, or null when unknown (no database, private address, not in it, or the
     * lookup failed: a lookup problem must never fail the tracking request).
     */
    public Location lookup(String ipAddress) {
        if (reader == null || ipAddress == null || !IP_LITERAL.matcher(ipAddress.trim()).matches()) {
            return null;
        }
        try {
            InetAddress address = InetAddress.getByName(ipAddress.trim());
            if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()
                    || address.isAnyLocalAddress()) {
                return null;
            }
            if (hasCities) {
                return reader.tryCity(address)
                        .map(r -> new Location(r.getCountry().getIsoCode(), truncate(r.getCity().getName())))
                        .orElse(null);
            }
            return reader.tryCountry(address).map(r -> new Location(r.getCountry().getIsoCode(), null)).orElse(null);
        } catch (Exception e) {
            log.debug("GeoIP lookup of {} failed: {}", ipAddress, e.getMessage());
            return null;
        }
    }

    private static String truncate(String city) {
        return city == null || city.length() <= MAX_CITY ? city : city.substring(0, MAX_CITY);
    }

    @Override
    public void destroy() throws IOException {
        if (reader != null) reader.close();
    }
}
