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
 * {@code sentAt} once it has started sending. The {@code total...} counters are kept up to date by the sending
 * worker and the SES webhook handler, and power the stats on the campaign detail and analytics pages.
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