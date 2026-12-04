package com.mailengine.mailengine.dto.response;

import com.mailengine.mailengine.entity.enums.JobStatus;
import lombok.Builder;
import lombok.Data;

import java.time.Instant;

/**
 * Response DTO for campaign sending progress.
 * Returned by GET /api/campaigns/{id}/job-status.
 */
@Data
@Builder
public class JobStatusResponse {

    private JobStatus status;
    private Integer totalEmails;
    private Integer sentCount;
    private Integer failedCount;
    /** Not sent because the recipient unsubscribed, bounced or complained after the campaign was queued. */
    private Integer skippedCount;
    private Integer progress;
    private Instant startedAt;
    private Instant completedAt;
    private Long estimatedSecondsRemaining;
}