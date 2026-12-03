package com.mailengine.mailengine.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * In-memory caching (Caffeine) for the analytics queries, which aggregate every tracking event of a campaign
 * on each request: a dashboard refreshing every few seconds would otherwise repeat the same heavy queries.
 * Entries expire {@code app.analytics.cache-ttl} after they are computed (default 60 s), so numbers can lag
 * that much behind while a campaign sends. Per application instance.
 */
@Configuration
@EnableCaching
public class CacheConfig {

    public static final String OVERVIEW = "analyticsOverview";
    public static final String TIMELINE = "analyticsTimeline";
    public static final String LINKS = "analyticsLinks";
    public static final String DEVICES = "analyticsDevices";
    public static final String GEOGRAPHY = "analyticsGeography";
    public static final String ENGAGEMENT_SCORES = "engagementScores";

    @Bean
    public CacheManager cacheManager(@Value("${app.analytics.cache-ttl:60s}") Duration ttl) {
        CaffeineCacheManager manager = new CaffeineCacheManager(OVERVIEW, TIMELINE, LINKS, DEVICES, GEOGRAPHY, ENGAGEMENT_SCORES);
        manager.setCaffeine(Caffeine.newBuilder().expireAfterWrite(ttl).maximumSize(1_000));
        manager.setAllowNullValues(false);
        return manager;
    }
}
