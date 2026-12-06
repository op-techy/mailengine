package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;

/**
 * Clicks on one link of a campaign. {@code clickRate} is {@code clicks} (every click event) over delivered
 * emails, as a percentage.
 */
@Data
@Builder
public class LinkPerformance {
    private String linkUrl;
    private int clicks;
    private int uniqueClicks;
    private double clickRate;
}