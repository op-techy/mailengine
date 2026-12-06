package com.mailengine.mailengine.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The confirmation URL comes from a posted message, so only SNS's own confirmation endpoint may be visited. */
class SnsSubscriptionConfirmerTest {

    static final String SUBSCRIBE_URL = "https://sns.eu-north-1.amazonaws.com/?Action=ConfirmSubscription"
            + "&TopicArn=arn:aws:sns:eu-north-1:111111111111:ses-events&Token=abc";

    final List<URI> visited = new ArrayList<>();

    @Test
    void snsConfirmationUrlIsVisited() {
        var confirmer = new SnsSubscriptionConfirmer(uri -> { visited.add(uri); return 200; });

        assertThat(confirmer.confirm(SUBSCRIBE_URL)).isTrue();
        assertThat(visited).containsExactly(URI.create(SUBSCRIBE_URL));
    }

    @Test
    void chinaRegionHostIsTrusted() {
        assertThat(SnsSubscriptionConfirmer.trustedSubscribeUrl(
                "https://sns.cn-north-1.amazonaws.com.cn/?Action=ConfirmSubscription&Token=abc")).isNotNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "http://sns.eu-north-1.amazonaws.com/?Action=ConfirmSubscription&Token=abc",
            "https://sns.eu-north-1.amazonaws.com.evil.test/?Action=ConfirmSubscription&Token=abc",
            "https://evil.test/?Action=ConfirmSubscription&Token=abc",
            "https://sns.eu-north-1.amazonaws.com:8443/?Action=ConfirmSubscription&Token=abc",
            "https://user@sns.eu-north-1.amazonaws.com/?Action=ConfirmSubscription&Token=abc",
            "https://sns.eu-north-1.amazonaws.com/?Action=Unsubscribe&SubscriptionArn=x",
            "not a url"
    })
    void anyOtherUrlIsNeverVisited(String url) {
        var confirmer = new SnsSubscriptionConfirmer(uri -> { visited.add(uri); return 200; });

        assertThat(confirmer.confirm(url)).isFalse();
        assertThat(visited).isEmpty();
    }

    @Test
    void confirmationIsReportedFailedWhenSnsRefusesOrCannotBeReached() {
        assertThat(new SnsSubscriptionConfirmer(uri -> 403).confirm(SUBSCRIBE_URL)).isFalse();
        assertThat(new SnsSubscriptionConfirmer(uri -> { throw new IllegalStateException("timeout"); })
                .confirm(SUBSCRIBE_URL)).isFalse();
    }
}
