package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class DeviceBreakdown {
    private String deviceType;   // "Desktop", "Mobile", "Tablet", "Robot"
    private int opens;           // open events on this device, repeat opens included
    private int uniqueOpens;     // recipients who opened on this device (once each, but on every device they used)
    private int clicks;
    private double percentage;
}