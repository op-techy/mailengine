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
    private int opens;        // open events in the hour, repeat opens included
    private int uniqueOpens;  // recipients whose first open was in the hour
    private int clicks;       // click events in the hour, repeat clicks included
    private int uniqueClicks; // recipients whose first click was in the hour
    private int unsubscribes;       // unsubscribe events in the hour, repeats included
    private int uniqueUnsubscribes; // recipients whose first unsubscribe was in the hour
}