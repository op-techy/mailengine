package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;
import java.time.Instant;

/**
 * A single data point for the opens/clicks timeline chart.
 */
@Data
@Builder
public class TimelineDataPoint {
    private Instant timestamp;
    private String period; // e.g., "2026-04-09T12:00:00Z" (hourly bucket)
    private int opens;
    private int clicks;
    private int unsubscribes;
}