package com.mailengine.mailengine.dto.campaign;

import com.mailengine.mailengine.entity.enums.JobStatus;
import lombok.Builder;
import lombok.Getter;
import java.time.Instant;

// This DTO is what gets sent back when the frontend polls for live sending progress.
// @Builder lets the service construct it cleanly: JobStatusResponse.builder().status(...).build()
// No @Setter needed — this object is built once and sent out, never modified.
@Getter
@Builder
public class JobStatusResponse {

    // Current state of the job: queued, processing, paused, completed, failed, cancelled
    private JobStatus status;

    // Total number of emails loaded into the queue when the campaign started sending
    private Integer totalEmails;

    // How many have been successfully handed off to SES so far
    private Integer sentCount;

    // How many have permanently failed after exhausting retries
    private Integer failedCount;

    // Computed percentage (0–100) — used to fill the progress bar on the frontend
    private Integer progress;

    // When the worker started processing this job
    private Instant startedAt;

    // Null until the job finishes — set when status becomes completed/failed/cancelled
    private Instant completedAt;

    // Rough seconds-remaining estimate based on current send rate — null if not calculable
    private Long estimatedSecondsRemaining;
}