package com.mailengine.mailengine.service;

import com.mailengine.mailengine.entity.EngagementScore;
import com.mailengine.mailengine.repository.EngagementScoreRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Computes and stores recipient engagement scores on a nightly schedule.
 *
 * <p>Engagement scores (0-100) measure how actively a recipient interacts with
 * emails over the past 90 days. They are used to:
 * <ul>
 *   <li>Identify and re-engage disengaged subscribers.</li>
 *   <li>Suppress cold leads to protect sender reputation.</li>
 *   <li>Inform optimal send-time recommendations.</li>
 * </ul>
 *
 * <p>The score is a weighted composite of three signals:
 * <ol>
 *   <li><strong>Recency (40%)</strong> — how recently the recipient last engaged.
 *       No engagement in 90 days = 0 points.</li>
 *   <li><strong>Frequency (30%)</strong> — what fraction of campaigns they opened.</li>
 *   <li><strong>Click depth (30%)</strong> — clicks per open (measures quality of engagement).</li>
 * </ol>
 *
 * <p>Categories based on total score:
 * <ul>
 *   <li>{@code high}     — score ≥ 70</li>
 *   <li>{@code medium}   — score ≥ 40</li>
 *   <li>{@code low}      — score > 0</li>
 *   <li>{@code inactive} — score = 0 or never sent to</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class EngagementScoreService {

    private final EngagementScoreRepository engagementScoreRepository;

    /**
     * Nightly scheduled job that recalculates scores for all active recipients.
     *
     * <p>Runs at 2:00 AM every day (server time). Low-traffic window minimises
     * impact on the sending worker.
     *
     * <p>Step 1: Refresh raw activity counts (sent, opened, clicked in last 90 days)
     *            using a single bulk SQL upsert — much faster than per-row JPA updates.
     * <p>Step 2: Load all scores and recalculate the composite score in Java,
     *            then save the updated records.
     */
    @Scheduled(cron = "0 0 2 * * *")
    @Transactional
    public void updateAllScores() {
        log.info("Starting nightly engagement score update");

        // Step 1: Refresh raw counts from tracking_events via a bulk SQL upsert
        engagementScoreRepository.refreshEngagementCounts();

        // Step 2: Recalculate the composite score for each recipient in Java
        List<EngagementScore> allScores = engagementScoreRepository.findAll();
        for (EngagementScore score : allScores) {
            calculateAndSetScore(score);
            engagementScoreRepository.save(score);
        }

        log.info("Engagement scores updated for {} recipients", allScores.size());
    }

    /**
     * Calculates and sets the composite engagement score (0-100) on the given record.
     *
     * @param score the engagement score record to update in place
     */
    private void calculateAndSetScore(EngagementScore score) {
        int sent   = score.getCampaignsSent()    != null ? score.getCampaignsSent()    : 0;
        int opened = score.getCampaignsOpened()  != null ? score.getCampaignsOpened()  : 0;
        int clicked= score.getCampaignsClicked() != null ? score.getCampaignsClicked() : 0;

        // If this recipient has never been sent an email, score is zero
        if (sent == 0) {
            score.setScore(BigDecimal.ZERO);
            score.setCategory("inactive");
            return;
        }

        // ── 1. Recency (40%) ──────────────────────────────────────────────────
        // Use the most recent activity (click beats open as stronger signal)
        Instant lastActivity = score.getLastClickAt() != null
                ? score.getLastClickAt()
                : score.getLastOpenAt();

        double recencyScore = 0.0;
        if (lastActivity != null) {
            long daysSince = ChronoUnit.DAYS.between(lastActivity, Instant.now());
            // Cap at 90 days — anything older contributes 0 to recency
            daysSince = Math.min(daysSince, 90);
            // Linear decay: 0 days ago = 40 points, 90 days ago = 0 points
            recencyScore = Math.max(0, 1.0 - (daysSince / 90.0)) * 40.0;
        }

        // ── 2. Frequency (30%) ────────────────────────────────────────────────
        // Open rate: what fraction of sent campaigns were opened?
        double openRate = (double) opened / sent;
        double frequencyScore = Math.min(openRate, 1.0) * 30.0;

        // ── 3. Click depth (30%) ──────────────────────────────────────────────
        // Clicks per open: measures quality of engagement (not just passive opens)
        double clickDepth = opened > 0 ? (double) clicked / opened : 0.0;
        double clickScore = Math.min(clickDepth, 1.0) * 30.0;

        // Combine and round to 2 decimal places
        double total = recencyScore + frequencyScore + clickScore;
        score.setScore(BigDecimal.valueOf(total).setScale(2, RoundingMode.HALF_UP));

        // Categorise
        if      (total >= 70) score.setCategory("high");
        else if (total >= 40) score.setCategory("medium");
        else if (total  > 0 ) score.setCategory("low");
        else                  score.setCategory("inactive");
    }

    /**
     * Returns all engagement scores for the given account.
     * Used by the analytics API endpoint.
     *
     * @param accountId the account to query
     * @return list of {@link EngagementScore} entities
     */
    public List<EngagementScore> getScoresForAccount(Long accountId) {
        return engagementScoreRepository.findByAccountId(accountId);
    }
}
