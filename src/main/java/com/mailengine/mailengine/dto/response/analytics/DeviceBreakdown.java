package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;

/**
 * Opens and clicks on one device type ("Desktop", "Mobile", "Tablet" or "Robot").
 *
 * <p>{@code opens} and {@code clicks} count every event, repeats included. {@code uniqueOpens} counts the
 * recipients who opened on this device: someone who used two devices counts on both.
 *
 * <p>{@code percentage} is the device's share of people, not events: the recipients who opened or clicked on it,
 * over the same count summed across devices. The devices add up to 100, give or take rounding.
 */
@Data
@Builder
public class DeviceBreakdown {
    private String deviceType;
    private int opens;
    private int uniqueOpens;
    private int clicks;
    private double percentage;
}
