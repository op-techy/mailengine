package com.mailengine.mailengine.service;

import com.maxmind.db.Metadata;
import com.maxmind.geoip2.DatabaseReader;
import com.maxmind.geoip2.model.CityResponse;
import com.maxmind.geoip2.model.CountryResponse;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** GeoIpService on a MaxMind database (the reader is mocked: GeoLite2 files need a MaxMind licence key). */
class GeoIpServiceTest {

    private static DatabaseReader reader(String type) {
        DatabaseReader reader = mock(DatabaseReader.class);
        Metadata metadata = mock(Metadata.class);
        when(metadata.getDatabaseType()).thenReturn(type);
        when(reader.getMetadata()).thenReturn(metadata);
        return reader;
    }

    @Test
    void cityDatabaseGivesCountryAndCity() throws Exception {
        DatabaseReader reader = reader("GeoLite2-City");
        CityResponse city = mock(CityResponse.class, RETURNS_DEEP_STUBS);
        when(city.getCountry().getIsoCode()).thenReturn("NG");
        when(city.getCity().getName()).thenReturn("Lagos");
        when(reader.tryCity(InetAddress.getByName("102.89.1.1"))).thenReturn(Optional.of(city));

        assertThat(new GeoIpService(reader).lookup("102.89.1.1")).isEqualTo(new GeoIpService.Location("NG", "Lagos"));
    }

    @Test
    void countryDatabaseGivesTheCountryOnly() throws Exception {
        DatabaseReader reader = reader("GeoLite2-Country");
        CountryResponse country = mock(CountryResponse.class, RETURNS_DEEP_STUBS);
        when(country.getCountry().getIsoCode()).thenReturn("GH");
        when(reader.tryCountry(any())).thenReturn(Optional.of(country));

        assertThat(new GeoIpService(reader).lookup("41.66.1.1")).isEqualTo(new GeoIpService.Location("GH", null));
        verify(reader, never()).tryCity(any());
    }

    /** A host name such as example.com must not even cause a DNS lookup. */
    @Test
    void privateAndInvalidAddressesAreNotLookedUp() throws Exception {
        DatabaseReader reader = reader("GeoLite2-City");
        GeoIpService geo = new GeoIpService(reader);

        for (String ip : new String[]{"127.0.0.1", "10.1.2.3", "192.168.0.9", "::1", "fe80::1", "example.com", "", null}) {
            assertThat(geo.lookup(ip)).as(String.valueOf(ip)).isNull();
        }
        verify(reader, never()).tryCity(any());
    }

    @Test
    void unknownAddressesAndReaderErrorsGiveNothing() throws Exception {
        DatabaseReader reader = reader("GeoLite2-City");
        when(reader.tryCity(InetAddress.getByName("8.8.8.8"))).thenReturn(Optional.empty());
        when(reader.tryCity(InetAddress.getByName("8.8.4.4"))).thenThrow(new java.io.IOException("corrupt"));
        GeoIpService geo = new GeoIpService(reader);

        assertThat(geo.lookup("8.8.8.8")).isNull();
        assertThat(geo.lookup("8.8.4.4")).isNull();
    }
}
