package com.mailengine.mailengine.entity;

import com.mailengine.mailengine.entity.enums.QueueStatus;
import jakarta.persistence.*;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.ColumnDefault;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import java.time.Instant;

/**
 * Represents a single personalised email waiting to be sent.
 * One row is created per recipient when a campaign send is triggered.
 * The htmlContent at this point already has merge tags replaced,
 * tracking pixels injected, and links rewritten for click tracking.
 *
 * The sending worker claims rows in batches using SELECT ... FOR UPDATE SKIP LOCKED,
 * which prevents two workers from picking up the same email simultaneously.
 *
 * Each row holds three unique tokens generated at queue time:
 *   - pixelToken  → used in the tracking pixel URL to detect opens
 *   - clickToken  → used in rewritten links to detect clicks
 *   - unsubToken  → used in the unsubscribe link to process opt-outs
 *
 * When any of these URLs are hit, the token is looked up here to identify
 * which campaign and recipient triggered the event.
 */
@Getter
@Setter
@Entity
@EntityListeners(AuditingEntityListener.class)
@Table(name = "email_queue")
public class EmailQueue {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "campaign_id")
    private Campaign campaign;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "recipient_id")
    private Recipient recipient;

    @Size(max = 255)
    @NotNull
    @Column(name = "to_email", nullable = false)
    private String toEmail;

    // Fully personalised HTML — ready to send as-is
    @NotNull
    @Column(name = "html_content", nullable = false, length = Integer.MAX_VALUE)
    private String htmlContent;

    @Size(max = 500)
    @NotNull
    @Column(name = "subject_line", nullable = false, length = 500)
    private String subjectLine;

    @Size(max = 255)
    @NotNull
    @Column(name = "from_name", nullable = false)
    private String fromName;

    @Size(max = 255)
    @NotNull
    @Column(name = "from_email", nullable = false)
    private String fromEmail;

    // pending → sending → sent/failed
    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 20)
    private QueueStatus status = QueueStatus.pending;

    // Tracks how many send attempts have been made — stops retrying after 3
    @ColumnDefault("0")
    @Column(name = "attempts")
    private Integer attempts;

    // Stores the SES error message if a send attempt fails
    @Column(name = "error_message", length = Integer.MAX_VALUE)
    private String errorMessage;

    // Set by the worker when it claims this row — prevents other workers from picking it up.
    // If a worker crashes mid-send, the lock expires and another worker can retry.
    @Column(name = "locked_until")
    private Instant lockedUntil;

    @CreatedDate
    @Column(name = "created_at", updatable = false)
    private Instant createdAt;

    // Populated once the email is successfully handed off to SES
    @Column(name = "sent_at")
    private Instant sentAt;

    // ── Tracking tokens ────────────────────────────────────────────────────────
    // Each token is a UUID generated when the email is added to the queue.
    // They are embedded in the email HTML and used to identify events when
    // the recipient opens, clicks, or unsubscribes.

    // Embedded in the 1x1 tracking pixel URL: /track/open/{pixelToken}
    // When the recipient's email client loads the pixel, we log an open event.
    @Column(name = "pixel_token", unique = true)
    private String pixelToken;

    // Embedded in every rewritten link: /track/click/{clickToken}
    // When the recipient clicks any link, we log a click event then redirect.
    @Column(name = "click_token", unique = true)
    private String clickToken;

    // Embedded in the unsubscribe link: /track/unsubscribe/{unsubToken}
    // When clicked, we mark the recipient as unsubscribed and show a confirmation page.
    @Column(name = "unsub_token", unique = true)
    private String unsubToken;
}