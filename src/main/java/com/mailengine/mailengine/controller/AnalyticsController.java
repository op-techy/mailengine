package com.mailengine.mailengine.controller;

import com.mailengine.mailengine.dto.response.analytics.*;
import com.mailengine.mailengine.service.AnalyticsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/analytics")
@RequiredArgsConstructor
public class AnalyticsController {

    private final AnalyticsService analyticsService;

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
    // GLOBAL ANALYTICS (ACCOUNT LEVEL) – TO BE ADDED LATER
    // ─────────────────────────────────────────────────────────────────────────────
}