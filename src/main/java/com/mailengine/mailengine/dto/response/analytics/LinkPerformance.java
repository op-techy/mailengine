package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class LinkPerformance {
    private String linkUrl;
    private int clicks;
    private int uniqueClicks;
    private double clickRate; // clicks / delivered
}