package com.mailengine.mailengine.entity;

import com.mailengine.mailengine.entity.enums.JobStatus;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.Instant;

/**
 * Tracks the live progress of a campaign's sending operation.
 * One job is created per campaign when sending begins.
 * The sending worker updates sentCount and failedCount after each batch.
 * The frontend polls GET /api/campaigns/{id}/job-status to display a live progress bar.
 *
 * <p>A campaign has one job at a time. Its status moves from queued to processing, then to completed, failed,
 * paused or cancelled. {@code totalEmails} is how many emails were queued and {@code queuedCount} how many still
 * wait for the worker. The worker adds to {@code sentCount} for each email sent, to {@code failedCount} when an
 * email runs out of retries, and to {@code skippedCount} when it drops an email because the recipient opted out
 * after it was queued. {@code errorMessage} holds the last error of the job itself, not of single emails.
 */
@Getter
@Setter
@Entity
@EntityListeners(AuditingEntityListener.class)
@Table(name = "campaign_jobs")
public class CampaignJob {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "campaign_id")
    private Campaign campaign;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20)
    private JobStatus status = JobStatus.queued;

    @ColumnDefault("0")
    @Column(name = "total_emails")
    private Integer totalEmails;

    @ColumnDefault("0")
    @Column(name = "queued_count")
    private Integer queuedCount;

    @ColumnDefault("0")
    @Column(name = "sent_count")
    private Integer sentCount;

    @ColumnDefault("0")
    @Column(name = "failed_count")
    private Integer failedCount;

    @ColumnDefault("0")
    @Column(name = "skipped_count")
    private Integer skippedCount;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "error_message", length = Integer.MAX_VALUE)
    private String errorMessage;

    @CreatedDate
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    @LastModifiedDate
    @Column(name = "updated_at")
    private Instant updatedAt;
}