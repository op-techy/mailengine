package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;
import java.time.Instant;

/**
 * One hour of the opens/clicks timeline chart; {@code period} is the hour's start, such as
 * {@code "2026-04-09T12:00:00Z"}.
 *
 * <p>{@code opens}, {@code clicks} and {@code unsubscribes} count every event in the hour, repeats included. The
 * {@code unique...} fields count recipients whose first open, click or unsubscribe was in the hour, so each person
 * counts once and the hours add up to the overview's unique counts.
 */
@Data
@Builder
public class TimelineDataPoint {
    private Instant timestamp;
    private String period;
    private int opens;
    private int uniqueOpens;
    private int clicks;
    private int uniqueClicks;
    private int unsubscribes;
    private int uniqueUnsubscribes;
}