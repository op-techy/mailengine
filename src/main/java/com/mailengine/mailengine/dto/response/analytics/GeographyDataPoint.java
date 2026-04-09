package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;

@Data
@Builder
public class GeographyDataPoint {
    private String countryCode;
    private String countryName;
    private String city;
    private int opens;
    private int clicks;
}