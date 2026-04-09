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

@Slf4j
@Service
@RequiredArgsConstructor
public class EngagementScoreService {

    private final EngagementScoreRepository engagementScoreRepository;

    /**
     * Nightly job that recalculates engagement scores for all active recipients.
     * Runs at 2:00 AM every day.
     */
    @Scheduled(cron = "0 0 2 * * *")
    @Transactional
    public void updateAllScores() {
        log.info("Starting nightly engagement score update");

        // Step 1: Refresh the raw counts (sent, opened, clicked) from the last 90 days
        engagementScoreRepository.refreshEngagementCounts();

        // Step 2: Fetch all scores and recalculate the composite score
        List<EngagementScore> allScores = engagementScoreRepository.findAll();
        for (EngagementScore score : allScores) {
            calculateAndSetScore(score);
            engagementScoreRepository.save(score);
        }

        log.info("Engagement scores updated for {} recipients", allScores.size());
    }

    /**
     * Calculates the engagement score (0–100) for a single recipient.
     */
    private void calculateAndSetScore(EngagementScore score) {
        int sent = score.getCampaignsSent() != null ? score.getCampaignsSent() : 0;
        int opened = score.getCampaignsOpened() != null ? score.getCampaignsOpened() : 0;
        int clicked = score.getCampaignsClicked() != null ? score.getCampaignsClicked() : 0;

        // If never sent anything, score is 0
        if (sent == 0) {
            score.setScore(BigDecimal.ZERO);
            score.setCategory("inactive");
            return;
        }

        // 1. Recency (40%) – days since last open or click
        Instant lastActivity = score.getLastClickAt() != null ? score.getLastClickAt() : score.getLastOpenAt();
        double recencyScore = 0.0;
        if (lastActivity != null) {
            long daysSince = ChronoUnit.DAYS.between(lastActivity, Instant.now());
            daysSince = Math.min(daysSince, 90);
            recencyScore = Math.max(0, 1.0 - (daysSince / 90.0)) * 40.0;
        }

        // 2. Frequency (30%) – open rate
        double openRate = (double) opened / sent;
        double frequencyScore = Math.min(openRate, 1.0) * 30.0;

        // 3. Click Depth (30%) – clicks per open
        double clickDepth = opened > 0 ? (double) clicked / opened : 0.0;
        double clickScore = Math.min(clickDepth, 1.0) * 30.0;

        double total = recencyScore + frequencyScore + clickScore;
        BigDecimal finalScore = BigDecimal.valueOf(total).setScale(2, RoundingMode.HALF_UP);
        score.setScore(finalScore);

        // Categorize
        if (total >= 70) {
            score.setCategory("high");
        } else if (total >= 40) {
            score.setCategory("medium");
        } else if (total > 0) {
            score.setCategory("low");
        } else {
            score.setCategory("inactive");
        }
    }

    /**
     * Returns engagement scores for an account (for API endpoint).
     */
    public List<EngagementScore> getScoresForAccount(Long accountId) {
        return engagementScoreRepository.findByAccountId(accountId);
    }
}