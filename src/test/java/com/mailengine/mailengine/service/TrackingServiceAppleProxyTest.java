package com.mailengine.mailengine.service;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/** Apple Mail Privacy Protection opens are recognised by Apple's network, 17.0.0.0/8. */
class TrackingServiceAppleProxyTest {

    @ParameterizedTest
    @ValueSource(strings = {"17.58.63.1", "17.0.0.0", "17.255.255.255", " 17.1.2.3 "})
    void addressesInApplesNetworkAreFlagged(String ip) {
        assertThat(TrackingService.isAppleMailProxy(ip)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"171.1.2.3", "117.1.2.3", "8.8.8.8", "16.255.255.255", "18.0.0.0",
            "2620:149::1", "17.1.2", "17.1.2.3.4", "17.1.2.256", "17.a.b.c", "17..2.3", "junk"})
    void otherAddressesAreNot(String ip) {
        assertThat(TrackingService.isAppleMailProxy(ip)).isFalse();
    }
}
