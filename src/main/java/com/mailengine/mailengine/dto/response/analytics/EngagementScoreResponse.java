package com.mailengine.mailengine.dto.response.analytics;

import java.math.BigDecimal;
import java.time.Instant;

/** One recipient's engagement score, as returned by GET /api/analytics/engagement-scores. */
public record EngagementScoreResponse(
        Long recipientId,
        String email,
        BigDecimal score,
        String category,
        Instant lastOpenAt,
        Instant lastClickAt,
        Integer campaignsSent,
        Integer campaignsOpened,
        Integer campaignsClicked,
        Instant updatedAt) {
}
