package com.mailengine.mailengine.dto.response.analytics;

import lombok.Builder;
import lombok.Data;

/**
 * High-level stats for a campaign's performance.
 *
 * <p>{@code totalBounced}, {@code totalOpened}, {@code totalClicked} and {@code totalUnsubscribed} count events,
 * repeats included; the {@code unique...} fields count recipients, once each. Also:
 * <ul>
 *   <li>{@code totalDelivered} counts recipients with a delivery event. Without any delivery events it falls back
 *       to {@code totalSent - uniqueBounces}.</li>
 *   <li>{@code appleProxyOpens} counts open events from Apple Mail Privacy Protection's pre-fetching proxy.</li>
 *   <li>{@code adjustedOpens} counts recipients with a real open: one not from Apple's proxy, or a click.</li>
 * </ul>
 *
 * <p>Rates are percentages of people, not events. {@code openRate}, {@code adjustedOpenRate}, {@code clickRate}
 * and {@code unsubscribeRate} divide {@code uniqueOpens}, {@code adjustedOpens}, {@code uniqueClicks} and
 * {@code uniqueUnsubscribes} by {@code totalDelivered}; {@code bounceRate} divides {@code uniqueBounces} by
 * {@code totalSent}.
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
    private int uniqueBounces;
    private int totalOpened;
    private int uniqueOpens;
    private int appleProxyOpens;
    private int adjustedOpens;
    private int totalClicked;
    private int uniqueClicks;
    private int totalUnsubscribed;
    private int uniqueUnsubscribes;
    private int totalComplaints;
    private double openRate;
    private double adjustedOpenRate;
    private double clickRate;
    private double bounceRate;
    private double unsubscribeRate;
}