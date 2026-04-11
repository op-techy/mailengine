package com.mailengine.mailengine.dto.request;

import com.mailengine.mailengine.entity.enums.JobStatus;
import lombok.Builder;
import lombok.Getter;
import java.time.Instant;

<<<<<<< HEAD
// This DTO is what gets sent back when the frontend polls for live sending progress.
// @Builder lets the service construct it cleanly: JobStatusResponse.builder().status(...).build()
// No @Setter needed — this object is built once and sent out, never modified.
=======
/**
 * Response DTO returned by GET /api/campaigns/{id}/job-status.
 *
 * <p>The frontend polls this endpoint every 3-5 seconds while a campaign is
 * sending to update the live progress bar shown to the user.
 *
 * <p>Built by {@link com.mailengine.mailengine.service.CampaignSendingService#getJobStatus}.
 * Uses {@code @Builder} so the service can construct it cleanly without a constructor.
 * No setters — this object is built once and returned, never modified.
 */
>>>>>>> Ahmed_Branch
@Getter
@Builder
public class JobStatusResponse {

<<<<<<< HEAD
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
=======
    /** Current job state: queued, processing, paused, completed, failed, or cancelled. */
    private JobStatus status;

    /** Total emails loaded into the email_queue when sending started. */
    private Integer totalEmails;

    /** How many have been successfully handed off to SES/SMTP so far. */
    private Integer sentCount;

    /** How many have permanently failed after exhausting all 3 retry attempts. */
    private Integer failedCount;

    /**
     * Computed send progress as a whole-number percentage (0-100).
     * Formula: (sentCount + failedCount) / totalEmails * 100
     */
    private Integer progress;

    /** Timestamp when the sending worker started processing this job. */
    private Instant startedAt;

    /** Null while still in progress; set when status reaches a terminal state. */
    private Instant completedAt;

    /**
     * Rough seconds-remaining estimate based on the current send rate.
     * Null if there is not enough data yet (e.g. job just started).
     */
    private Long estimatedSecondsRemaining;
}
>>>>>>> Ahmed_Branch
