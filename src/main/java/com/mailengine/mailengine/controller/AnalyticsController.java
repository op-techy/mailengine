package com.mailengine.mailengine.controller;

import com.mailengine.mailengine.dto.response.analytics.*;
import com.mailengine.mailengine.entity.EngagementScore;
import com.mailengine.mailengine.service.AnalyticsService;
import com.mailengine.mailengine.service.EngagementScoreService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * REST controller exposing campaign-level and account-level analytics endpoints.
 *
 * <p>Base path: {@code /api/analytics}
 * <p>All endpoints require authentication (JWT).
 *
 * <p>Campaign analytics are computed on-demand by querying the
 * {@code tracking_events} table. Engagement scores are pre-computed nightly
 * by {@link com.mailengine.mailengine.service.EngagementScoreService}.
 */
@RestController
@RequestMapping("/api/analytics")
@RequiredArgsConstructor
public class AnalyticsController {

    private final AnalyticsService analyticsService;
    private final EngagementScoreService engagementScoreService;

    // ─────────────────────────────────────────────────────────────────────────
    // CAMPAIGN ANALYTICS
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Returns high-level stats for a campaign: sent, delivered, opens, clicks,
     * bounces, unsubscribes, complaints, and computed rates.
     *
     * <p>GET /api/analytics/campaigns/{campaignId}/overview
     *
     * @param campaignId the campaign to summarize
     * @return a {@link CampaignAnalyticsOverview} DTO
     */
    @GetMapping("/campaigns/{campaignId}/overview")
    public ResponseEntity<CampaignAnalyticsOverview> getCampaignOverview(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getCampaignOverview(campaignId));
    }

    /**
     * Returns hourly open/click/unsubscribe counts for the campaign timeline chart.
     *
     * <p>GET /api/analytics/campaigns/{campaignId}/timeline
     *
     * @param campaignId the campaign to chart
     * @return list of {@link TimelineDataPoint} objects, each representing one hour
     */
    @GetMapping("/campaigns/{campaignId}/timeline")
    public ResponseEntity<List<TimelineDataPoint>> getTimeline(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getTimeline(campaignId));
    }

    /**
     * Returns click counts per unique link in the campaign.
     *
     * <p>GET /api/analytics/campaigns/{campaignId}/links
     *
     * @param campaignId the campaign to analyze
     * @return list of {@link LinkPerformance} objects sorted by clicks descending
     */
    @GetMapping("/campaigns/{campaignId}/links")
    public ResponseEntity<List<LinkPerformance>> getLinkPerformance(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getLinkPerformance(campaignId));
    }

    /**
     * Returns the distribution of opens and clicks by device type (Desktop, Mobile, Tablet).
     *
     * <p>GET /api/analytics/campaigns/{campaignId}/devices
     *
     * @param campaignId the campaign to analyze
     * @return list of {@link DeviceBreakdown} objects
     */
    @GetMapping("/campaigns/{campaignId}/devices")
    public ResponseEntity<List<DeviceBreakdown>> getDeviceBreakdown(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getDeviceBreakdown(campaignId));
    }

    /**
     * Returns opens and clicks aggregated by country and city (requires GeoIP data).
     *
     * <p>GET /api/analytics/campaigns/{campaignId}/geography
     *
     * @param campaignId the campaign to analyze
     * @return list of {@link GeographyDataPoint} objects
     */
    @GetMapping("/campaigns/{campaignId}/geography")
    public ResponseEntity<List<GeographyDataPoint>> getGeographyData(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getGeographyData(campaignId));
    }

    // ─────────────────────────────────────────────────────────────────────────
    // ENGAGEMENT SCORES
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Returns all engagement scores for the authenticated account.
     *
     * <p>Scores are pre-computed nightly (2 AM) by
     * {@link com.mailengine.mailengine.service.EngagementScoreService}.
     * Each score is a composite of recency, open frequency, and click depth
     * categorised as: high, medium, low, or inactive.
     *
     * <p>GET /api/analytics/engagement-scores
     *
     * @return list of {@link EngagementScore} entities
     */
    @GetMapping("/engagement-scores")
    public ResponseEntity<List<EngagementScore>> getEngagementScores() {
        // TODO: extract accountId from SecurityContextHolder when auth is fully wired
        Long accountId = 2L; // hardcoded for testing — replace with authenticated user's account
        return ResponseEntity.ok(engagementScoreService.getScoresForAccount(accountId));
    }

    /**
     * Manually triggers an engagement-score refresh for all recipients.
     * Normally this runs automatically at 2 AM; this endpoint is for testing.
     *
     * <p>POST /api/analytics/engagement-scores/refresh
     *
     * @return a confirmation message
     */
    @PostMapping("/engagement-scores/refresh")
    public ResponseEntity<Map<String, String>> triggerScoreRefresh() {
        engagementScoreService.updateAllScores();
        return ResponseEntity.ok(Map.of("message", "Engagement scores refresh triggered"));
    }
}
