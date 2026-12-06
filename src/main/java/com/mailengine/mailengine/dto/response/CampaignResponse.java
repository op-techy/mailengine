package com.mailengine.mailengine.dto.response;

import com.mailengine.mailengine.entity.enums.CampaignStatus;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Outgoing response body returned to the frontend after any campaign operation.
 * Used as the response for:
 *   GET  /api/campaigns              (list — wrapped in a Page)
 *   GET  /api/campaigns/{id}         (single campaign with full stats)
 *   POST /api/campaigns              (newly created campaign)
 *   PUT  /api/campaigns/{id}         (updated campaign)
 *
 * We never return the raw entity directly to the frontend — the DTO gives us
 * control over exactly what data is exposed and in what shape.
 *
 * <p>{@code scheduledAt} is set once the campaign has been scheduled (and stays set after it is sent), and
 * {@code sentAt} once it has started sending. {@code totalRecipients} and {@code totalSent} are kept by the
 * sending worker. The other {@code total...} counters are worked out from the campaign's tracking events when the
 * campaign is read, with the analytics overview's definitions: {@code totalDelivered} counts recipients (sent minus
 * bounced recipients until SES reports deliveries), the others count events, repeats included.
 */
@Getter
@Setter
@Builder
public class CampaignResponse {

    private Long id;
    private String name;
    private String subjectLine;
    private String fromName;
    private String fromEmail;

    private CampaignStatus status;

    private Instant scheduledAt;
    private String timezone;

    private Instant sentAt;
    private Instant createdAt;

    private Integer totalRecipients;
    private Integer totalSent;
    private Integer totalDelivered;
    private Integer totalBounced;
    private Integer totalOpened;
    private Integer totalClicked;
    private Integer totalComplained;
    private Integer totalUnsubscribed;
}