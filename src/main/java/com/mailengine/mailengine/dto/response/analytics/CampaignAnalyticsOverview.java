package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;

/**
 * High‑level stats for a campaign's performance.
 */
@Data
@Builder
public class CampaignAnalyticsOverview {
    private Long campaignId;
    private String campaignName;
    private int totalRecipients;
    private int totalSent;
    private int totalDelivered;
    private int totalBounced;
    private int totalOpened;
    private int totalClicked;
    private int totalUnsubscribed;
    private int totalComplaints;
    private double openRate;      // opened / delivered
    private double clickRate;     // clicked / delivered
    private double bounceRate;    // bounced / sent
    private double unsubscribeRate; // unsubscribed / delivered
}