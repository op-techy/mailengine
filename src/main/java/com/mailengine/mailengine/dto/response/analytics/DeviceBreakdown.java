package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class DeviceBreakdown {
    private String deviceType;   // "Desktop", "Mobile", "Tablet", "Robot"
    private int opens;
    private int clicks;
    private double percentage;
}