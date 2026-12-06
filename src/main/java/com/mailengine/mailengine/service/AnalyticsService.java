package com.mailengine.mailengine.service;

import com.mailengine.mailengine.config.CacheConfig;
import com.mailengine.mailengine.dto.response.analytics.*;
import com.mailengine.mailengine.entity.Campaign;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.repository.CampaignRepository;
import com.mailengine.mailengine.repository.TrackingEventRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Tuple;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AnalyticsService {

    private final CampaignRepository campaignRepository;
    private final TrackingEventRepository trackingEventRepository;
    @PersistenceContext
    private EntityManager entityManager;

    /**
     * Returns high-level statistics for a given campaign.
     *
     * <p>Rates count people, not events: someone who opens, clicks or unsubscribes three times counts once, so
     * no rate can pass 100%. Bounces and deliveries count recipients too, because a transient bounce is often
     * followed by a permanent one for the same email, and SNS may deliver a notification twice. Without any
     * delivery events, delivered falls back to sent minus bounced recipients.
     *
     * <p>Apple Mail Privacy Protection fetches every image, the tracking pixel included, whether or not anyone
     * reads the email, so those opens prove nothing. For the adjusted open rate a recipient counts as a real
     * opener after an open from anywhere else, or after any click (a click needs a person, even if Apple fetched
     * the images first).
     */
    @Cacheable(CacheConfig.OVERVIEW)
    public CampaignAnalyticsOverview getCampaignOverview(Long campaignId) {
        Campaign campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new ResourceNotFoundException("Campaign not found"));

        String jpql = """
                SELECT
                    te.eventType,
                    COUNT(te)
                FROM TrackingEvent te
                WHERE te.campaign.id = :campaignId
                GROUP BY te.eventType
                """;
        List<Object[]> results = entityManager.createQuery(jpql, Object[].class)
                .setParameter("campaignId", campaignId)
                .getResultList();

        int opens = 0, clicks = 0, unsubs = 0, bounces = 0, complaints = 0;
        for (Object[] row : results) {
            String type = (String) row[0];
            Long count = (Long) row[1];
            switch (type) {
                case "open"        -> opens = count.intValue();
                case "click"       -> clicks = count.intValue();
                case "unsubscribe" -> unsubs = count.intValue();
                case "bounce"      -> bounces = count.intValue();
                case "complaint"   -> complaints = count.intValue();
            }
        }

        Tuple openers = (Tuple) entityManager.createNativeQuery("""
                SELECT
                    COUNT(DISTINCT recipient_id) FILTER (WHERE event_type = 'open') AS unique_opens,
                    COUNT(DISTINCT recipient_id) FILTER (WHERE event_type = 'click') AS unique_clicks,
                    COUNT(DISTINCT recipient_id) FILTER (WHERE event_type = 'unsubscribe') AS unique_unsubscribes,
                    COUNT(DISTINCT recipient_id) FILTER (WHERE event_type = 'bounce') AS unique_bounces,
                    COUNT(DISTINCT recipient_id) FILTER (WHERE event_type = 'delivery') AS unique_deliveries,
                    COUNT(*) FILTER (WHERE event_type = 'open' AND is_apple_proxy IS TRUE) AS apple_proxy_opens,
                    COUNT(DISTINCT recipient_id) FILTER (
                        WHERE event_type = 'click'
                           OR (event_type = 'open' AND is_apple_proxy IS NOT TRUE)) AS adjusted_opens
                FROM tracking_events
                WHERE campaign_id = :campaignId
                  AND event_type IN ('open', 'click', 'unsubscribe', 'bounce', 'delivery')
                """, Tuple.class)
                .setParameter("campaignId", campaignId)
                .getSingleResult();
        int uniqueOpens = openers.get("unique_opens", Number.class).intValue();
        int uniqueClicks = openers.get("unique_clicks", Number.class).intValue();
        int uniqueUnsubscribes = openers.get("unique_unsubscribes", Number.class).intValue();
        int uniqueBounces = openers.get("unique_bounces", Number.class).intValue();
        int uniqueDeliveries = openers.get("unique_deliveries", Number.class).intValue();
        int appleProxyOpens = openers.get("apple_proxy_opens", Number.class).intValue();
        int adjustedOpens = openers.get("adjusted_opens", Number.class).intValue();

        int totalSent = campaign.getTotalSent() != null ? campaign.getTotalSent() : 0;
        int totalRecipients = campaign.getTotalRecipients() != null ? campaign.getTotalRecipients() : 0;
        int delivered = delivered(uniqueDeliveries, totalSent, uniqueBounces);

        double openRate = delivered > 0 ? (uniqueOpens * 100.0) / delivered : 0.0;
        double adjustedOpenRate = delivered > 0 ? (adjustedOpens * 100.0) / delivered : 0.0;
        double clickRate = delivered > 0 ? (uniqueClicks * 100.0) / delivered : 0.0;
        double bounceRate = totalSent > 0 ? (uniqueBounces * 100.0) / totalSent : 0.0;
        double unsubscribeRate = delivered > 0 ? (uniqueUnsubscribes * 100.0) / delivered : 0.0;

        return CampaignAnalyticsOverview.builder()
                .campaignId(campaignId)
                .campaignName(campaign.getName())
                .totalRecipients(totalRecipients)
                .totalSent(totalSent)
                .totalDelivered(delivered)
                .totalBounced(bounces)
                .uniqueBounces(uniqueBounces)
                .totalOpened(opens)
                .uniqueOpens(uniqueOpens)
                .appleProxyOpens(appleProxyOpens)
                .adjustedOpens(adjustedOpens)
                .totalClicked(clicks)
                .uniqueClicks(uniqueClicks)
                .totalUnsubscribed(unsubs)
                .uniqueUnsubscribes(uniqueUnsubscribes)
                .totalComplaints(complaints)
                .openRate(round(openRate))
                .adjustedOpenRate(round(adjustedOpenRate))
                .clickRate(round(clickRate))
                .bounceRate(round(bounceRate))
                .unsubscribeRate(round(unsubscribeRate))
                .build();
    }

    /**
     * Returns opens, clicks, and unsubscribes grouped by hour.
     *
     * <p>{@code uniqueOpens} counts each recipient once, in the hour of their first open, so the hours add up to
     * the overview's {@code uniqueOpens}. {@code uniqueClicks} and {@code uniqueUnsubscribes} do the same with
     * first clicks and first unsubscribes. {@code opens}, {@code clicks} and {@code unsubscribes} are every event
     * in the hour.
     */
    @Cacheable(CacheConfig.TIMELINE)
    public List<TimelineDataPoint> getTimeline(Long campaignId) {
        String sql = """
                WITH events AS (
                    SELECT
                        DATE_TRUNC('hour', created_at) AS hour_bucket,
                        COUNT(*) FILTER (WHERE event_type = 'open') AS opens,
                        COUNT(*) FILTER (WHERE event_type = 'click') AS clicks,
                        COUNT(*) FILTER (WHERE event_type = 'unsubscribe') AS unsubs
                    FROM tracking_events
                    WHERE campaign_id = :campaignId
                      AND event_type IN ('open', 'click', 'unsubscribe')
                    GROUP BY hour_bucket
                ),
                firsts AS (
                    -- each recipient's first open, first click and first unsubscribe
                    SELECT event_type, DATE_TRUNC('hour', MIN(created_at)) AS hour_bucket
                    FROM tracking_events
                    WHERE campaign_id = :campaignId
                      AND event_type IN ('open', 'click', 'unsubscribe')
                      AND recipient_id IS NOT NULL
                    GROUP BY recipient_id, event_type
                ),
                newcomers AS (
                    SELECT
                        hour_bucket,
                        COUNT(*) FILTER (WHERE event_type = 'open') AS unique_opens,
                        COUNT(*) FILTER (WHERE event_type = 'click') AS unique_clicks,
                        COUNT(*) FILTER (WHERE event_type = 'unsubscribe') AS unique_unsubs
                    FROM firsts
                    GROUP BY hour_bucket
                )
                SELECT e.hour_bucket, e.opens, e.clicks, e.unsubs,
                       COALESCE(n.unique_opens, 0) AS unique_opens,
                       COALESCE(n.unique_clicks, 0) AS unique_clicks,
                       COALESCE(n.unique_unsubs, 0) AS unique_unsubs
                FROM events e
                LEFT JOIN newcomers n ON n.hour_bucket = e.hour_bucket
                ORDER BY e.hour_bucket
                """;

        @SuppressWarnings("unchecked")
        List<Tuple> tuples = entityManager.createNativeQuery(sql, Tuple.class)
                .setParameter("campaignId", campaignId)
                .getResultList();

        return tuples.stream()
                .map(t -> {
                    Instant hour = utcInstant(t.get("hour_bucket"));
                    return TimelineDataPoint.builder()
                        .timestamp(hour)
                        .period(hour.toString())
                        .opens(t.get("opens", Long.class).intValue())
                        .uniqueOpens(t.get("unique_opens", Number.class).intValue())
                        .clicks(t.get("clicks", Long.class).intValue())
                        .uniqueClicks(t.get("unique_clicks", Number.class).intValue())
                        .unsubscribes(t.get("unsubs", Long.class).intValue())
                        .uniqueUnsubscribes(t.get("unique_unsubs", Number.class).intValue())
                        .build();
                })
                .collect(Collectors.toList());
    }

    /**
     * tracking_events.created_at is a TIMESTAMP column holding UTC wall-clock time (Hibernate writes instants
     * that way), so a value read back from a native query is read as UTC, not in the JVM's time zone.
     */
    private static Instant utcInstant(Object value) {
        if (value instanceof java.sql.Timestamp ts) return ts.toLocalDateTime().toInstant(java.time.ZoneOffset.UTC);
        if (value instanceof java.time.LocalDateTime ldt) return ldt.toInstant(java.time.ZoneOffset.UTC);
        if (value instanceof java.time.OffsetDateTime odt) return odt.toInstant();
        if (value instanceof Instant i) return i;
        throw new IllegalStateException("Unexpected timestamp type: " + (value == null ? "null" : value.getClass()));
    }

    /**
     * Returns click counts per unique link.
     */
    @Cacheable(CacheConfig.LINKS)
    public List<LinkPerformance> getLinkPerformance(Long campaignId) {
        Campaign campaign = campaignRepository.findById(campaignId)
                .orElseThrow(() -> new ResourceNotFoundException("Campaign not found"));
        int delivered = campaign.getTotalSent() != null ? campaign.getTotalSent() : 0;

        String sql = """
                SELECT
                    link_url,
                    COUNT(*) AS clicks,
                    COUNT(DISTINCT recipient_id) AS unique_clicks
                FROM tracking_events
                WHERE campaign_id = :campaignId
                  AND event_type = 'click'
                  AND link_url IS NOT NULL
                GROUP BY link_url
                ORDER BY clicks DESC
                """;

        @SuppressWarnings("unchecked")
        List<Tuple> tuples = entityManager.createNativeQuery(sql, Tuple.class)
                .setParameter("campaignId", campaignId)
                .getResultList();

        return tuples.stream()
                .map(t -> {
                    int clicks = t.get("clicks", Long.class).intValue();
                    double clickRate = delivered > 0 ? (clicks * 100.0) / delivered : 0.0;
                    return LinkPerformance.builder()
                            .linkUrl(t.get("link_url", String.class))
                            .clicks(clicks)
                            .uniqueClicks(t.get("unique_clicks", Long.class).intValue())
                            .clickRate(round(clickRate))
                            .build();
                })
                .collect(Collectors.toList());
    }

    /**
     * Returns the distribution of opens and clicks by device type.
     *
     * <p>{@code uniqueOpens} is the number of recipients who opened on that device. Someone who opened on two
     * devices counts on both, so the devices can add up to more than the overview's {@code uniqueOpens}.
     * {@code opens} is every open event.
     *
     * <p>{@code percentage} is the device's share of people, not events: the recipients who opened or clicked on
     * it, over the same count summed across devices, so the percentages add up to 100 (give or take rounding). Someone who used two
     * devices counts once on each; repeat opens and clicks don't change it.
     */
    @Cacheable(CacheConfig.DEVICES)
    public List<DeviceBreakdown> getDeviceBreakdown(Long campaignId) {
        String sql = """
                SELECT
                    device_type,
                    COUNT(*) FILTER (WHERE event_type = 'open') AS opens,
                    COUNT(DISTINCT recipient_id) FILTER (WHERE event_type = 'open') AS unique_opens,
                    COUNT(*) FILTER (WHERE event_type = 'click') AS clicks,
                    COUNT(DISTINCT recipient_id) FILTER (WHERE event_type IN ('open', 'click')) AS engaged
                FROM tracking_events
                WHERE campaign_id = :campaignId
                  AND device_type IS NOT NULL
                GROUP BY device_type
                ORDER BY opens DESC
                """;

        @SuppressWarnings("unchecked")
        List<Tuple> tuples = entityManager.createNativeQuery(sql, Tuple.class)
                .setParameter("campaignId", campaignId)
                .getResultList();

        long totalEngaged = tuples.stream()
                .mapToLong(t -> t.get("engaged", Number.class).longValue())
                .sum();

        return tuples.stream()
                .map(t -> {
                    long opens = t.get("opens", Long.class);
                    long clicks = t.get("clicks", Long.class);
                    long engaged = t.get("engaged", Number.class).longValue();
                    double percentage = totalEngaged > 0 ? (engaged * 100.0) / totalEngaged : 0.0;
                    return DeviceBreakdown.builder()
                            .deviceType(t.get("device_type", String.class))
                            .opens((int) opens)
                            .uniqueOpens(t.get("unique_opens", Number.class).intValue())
                            .clicks((int) clicks)
                            .percentage(round(percentage))
                            .build();
                })
                .collect(Collectors.toList());
    }

    /**
     * Returns opens and clicks aggregated by country and city. {@code countryName} is not filled in yet.
     */
    @Cacheable(CacheConfig.GEOGRAPHY)
    public List<GeographyDataPoint> getGeographyData(Long campaignId) {
        String sql = """
                SELECT
                    geo_country,
                    geo_city,
                    COUNT(*) FILTER (WHERE event_type = 'open') AS opens,
                    COUNT(*) FILTER (WHERE event_type = 'click') AS clicks
                FROM tracking_events
                WHERE campaign_id = :campaignId
                  AND geo_country IS NOT NULL
                GROUP BY geo_country, geo_city
                ORDER BY opens DESC
                """;

        @SuppressWarnings("unchecked")
        List<Tuple> tuples = entityManager.createNativeQuery(sql, Tuple.class)
                .setParameter("campaignId", campaignId)
                .getResultList();

        return tuples.stream()
                .map(t -> GeographyDataPoint.builder()
                        .countryCode(t.get("geo_country", String.class))
                        .countryName(null)
                        .city(t.get("geo_city", String.class))
                        .opens(t.get("opens", Long.class).intValue())
                        .clicks(t.get("clicks", Long.class).intValue())
                        .build())
                .collect(Collectors.toList());
    }

    /**
     * A campaign's engagement totals as {@code GET /api/campaigns} shows them, with the overview's definitions:
     * {@code delivered} counts recipients, the others count events. Unlike the overview they are not cached.
     */
    public record CampaignTotals(int delivered, int bounced, int opened, int clicked, int complained,
                                 int unsubscribed) {}

    /** The totals of each of the campaigns, from one query. */
    public Map<Long, CampaignTotals> totalsFor(Collection<Campaign> campaigns) {
        Map<Long, CampaignTotals> totals = new HashMap<>();
        if (campaigns.isEmpty()) return totals;

        Map<Long, Tuple> events = new HashMap<>();
        @SuppressWarnings("unchecked")
        List<Tuple> rows = entityManager.createNativeQuery("""
                SELECT
                    campaign_id,
                    COUNT(*) FILTER (WHERE event_type = 'open') AS opens,
                    COUNT(*) FILTER (WHERE event_type = 'click') AS clicks,
                    COUNT(*) FILTER (WHERE event_type = 'unsubscribe') AS unsubscribes,
                    COUNT(*) FILTER (WHERE event_type = 'bounce') AS bounces,
                    COUNT(*) FILTER (WHERE event_type = 'complaint') AS complaints,
                    COUNT(DISTINCT recipient_id) FILTER (WHERE event_type = 'bounce') AS unique_bounces,
                    COUNT(DISTINCT recipient_id) FILTER (WHERE event_type = 'delivery') AS unique_deliveries
                FROM tracking_events
                WHERE campaign_id IN (:ids)
                GROUP BY campaign_id
                """, Tuple.class)
                .setParameter("ids", campaigns.stream().map(Campaign::getId).toList())
                .getResultList();
        for (Tuple row : rows) {
            events.put(row.get("campaign_id", Number.class).longValue(), row);
        }

        for (Campaign campaign : campaigns) {
            Tuple row = events.get(campaign.getId());
            int sent = campaign.getTotalSent() != null ? campaign.getTotalSent() : 0;
            totals.put(campaign.getId(), row == null
                    ? new CampaignTotals(sent, 0, 0, 0, 0, 0)
                    : new CampaignTotals(
                            delivered(count(row, "unique_deliveries"), sent, count(row, "unique_bounces")),
                            count(row, "bounces"), count(row, "opens"), count(row, "clicks"),
                            count(row, "complaints"), count(row, "unsubscribes")));
        }
        return totals;
    }

    private static int count(Tuple row, String column) {
        return row.get(column, Number.class).intValue();
    }

    /** Recipients with a delivery event; without any, those sent to minus those whose email bounced. */
    private static int delivered(int uniqueDeliveries, int totalSent, int uniqueBounces) {
        return uniqueDeliveries > 0 ? uniqueDeliveries : Math.max(0, totalSent - uniqueBounces);
    }

    private double round(double value) {
        return BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }
}