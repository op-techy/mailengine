package com.mailengine.mailengine.dto.request;

import com.mailengine.mailengine.entity.enums.JobStatus;
import lombok.Builder;
import lombok.Getter;

import java.time.Instant;

// Returned when the frontend polls GET /api/campaigns/{id}/job-status
// every 3-5 seconds to update the live progress bar while a campaign is sending.
@Getter
@Builder
public class JobStatusResponse {

    // Current state: queued, processing, paused, completed, failed, cancelled
    private JobStatus status;

    // Total emails loaded into the queue when the campaign started sending
    private Integer totalEmails;

    // How many have been successfully handed off to SES so far
    private Integer sentCount;

    // How many have permanently failed after exhausting all retries
    private Integer failedCount;

    // Whole number percentage (0-100) — drives the progress bar on the frontend
    private Integer progress;

    // When the worker started processing this job
    private Instant startedAt;

    // Null until the job finishes — set when status becomes completed/failed/cancelled
    private Instant completedAt;

    // Rough seconds-remaining estimate — null if not enough data to calculate yet
    private Long estimatedSecondsRemaining;
}