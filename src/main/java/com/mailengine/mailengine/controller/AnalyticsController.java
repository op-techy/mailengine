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

@RestController
@RequestMapping("/api/analytics")
@RequiredArgsConstructor
public class AnalyticsController {

    private final AnalyticsService analyticsService;
    private final EngagementScoreService engagementScoreService;

    // ─────────────────────────────────────────────────────────────────────────────
    // CAMPAIGN ANALYTICS
    // ─────────────────────────────────────────────────────────────────────────────

    @GetMapping("/campaigns/{campaignId}/overview")
    public ResponseEntity<CampaignAnalyticsOverview> getCampaignOverview(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getCampaignOverview(campaignId));
    }

    @GetMapping("/campaigns/{campaignId}/timeline")
    public ResponseEntity<List<TimelineDataPoint>> getTimeline(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getTimeline(campaignId));
    }

    @GetMapping("/campaigns/{campaignId}/links")
    public ResponseEntity<List<LinkPerformance>> getLinkPerformance(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getLinkPerformance(campaignId));
    }

    @GetMapping("/campaigns/{campaignId}/devices")
    public ResponseEntity<List<DeviceBreakdown>> getDeviceBreakdown(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getDeviceBreakdown(campaignId));
    }

    @GetMapping("/campaigns/{campaignId}/geography")
    public ResponseEntity<List<GeographyDataPoint>> getGeographyData(@PathVariable Long campaignId) {
        return ResponseEntity.ok(analyticsService.getGeographyData(campaignId));
    }

    // ─────────────────────────────────────────────────────────────────────────────
    // ENGAGEMENT SCORES
    // ─────────────────────────────────────────────────────────────────────────────

    @GetMapping("/engagement-scores")
    public ResponseEntity<List<EngagementScore>> getEngagementScores() {
        // TODO: extract account ID from authenticated user
        Long accountId = 2L; // hardcoded for testing – replace with SecurityContext
        return ResponseEntity.ok(engagementScoreService.getScoresForAccount(accountId));
    }

    @PostMapping("/engagement-scores/refresh")
    public ResponseEntity<Map<String, String>> triggerScoreRefresh() {
        engagementScoreService.updateAllScores();
        return ResponseEntity.ok(Map.of("message", "Engagement scores refresh triggered"));
    }
}