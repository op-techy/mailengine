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
    private int totalDelivered;   // recipients with a delivery event, once each; sent - uniqueBounces without any
    private int totalBounced;     // bounce events, repeats included
    private int uniqueBounces;    // recipients whose email bounced
    private int totalOpened;      // open events, repeat opens included
    private int uniqueOpens;      // recipients who opened at least once
    private int appleProxyOpens;  // open events from Apple Mail Privacy Protection's pre-fetching proxy
    private int adjustedOpens;    // recipients with a real open: one not from Apple's proxy, or a click
    private int totalClicked;     // click events, repeat clicks included
    private int uniqueClicks;     // recipients who clicked at least once
    private int totalUnsubscribed; // unsubscribe events, repeats included
    private int uniqueUnsubscribes; // recipients who unsubscribed
    private int totalComplaints;
    private double openRate;      // uniqueOpens / delivered
    private double adjustedOpenRate; // adjustedOpens / delivered
    private double clickRate;     // uniqueClicks / delivered
    private double bounceRate;    // uniqueBounces / sent
    private double unsubscribeRate; // uniqueUnsubscribes / delivered
}