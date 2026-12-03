package com.mailengine.mailengine.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;

import java.time.Duration;

/**
 * In-memory token buckets (Bucket4j), one per key: each key may do {@code limit} actions per {@code period}, and
 * its allowance refills gradually. Buckets idle for longer than the period are forgotten (Caffeine), so memory
 * stays bounded however many keys (IP addresses, email addresses) show up.
 *
 * <p>Per application instance: with several instances, each one counts on its own.
 */
public final class RateLimiter {

    private final long limit;
    private final Duration period;
    private final Cache<String, Bucket> buckets;

    public RateLimiter(long limit, Duration period) {
        this.limit = limit;
        this.period = period;
        this.buckets = Caffeine.newBuilder().expireAfterAccess(period).maximumSize(100_000).build();
    }

    /** Takes one action from {@code key}'s allowance: 0 if allowed, otherwise the seconds until it is. */
    public long tryAcquire(String key) {
        Bucket bucket = buckets.get(key, k -> Bucket.builder()
                .addLimit(Bandwidth.builder().capacity(limit).refillGreedy(limit, period).build())
                .build());
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        return probe.isConsumed() ? 0 : Math.max(1, Duration.ofNanos(probe.getNanosToWaitForRefill()).toSeconds() + 1);
    }
}
