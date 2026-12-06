package com.mailengine.mailengine.service;

import com.mailengine.mailengine.config.CacheConfig;
import com.mailengine.mailengine.dto.response.analytics.EngagementScoreResponse;
import com.mailengine.mailengine.entity.EngagementScore;
import com.mailengine.mailengine.repository.EngagementScoreRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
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
     * Nightly, at 02:00: refreshes every engagement score. "Now" is passed in UTC, like every timestamp Hibernate
     * writes (see {@code EmailQueueRepository.claimBatch}).
     */
    @Scheduled(cron = "0 0 2 * * *")
    @Transactional
    @CacheEvict(value = CacheConfig.ENGAGEMENT_SCORES, allEntries = true)
    public void updateAllScores() {
        log.info("Starting nightly engagement score update");
        engagementScoreRepository.refreshEngagementCounts(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC));

        List<EngagementScore> allScores = engagementScoreRepository.findAll();
        for (EngagementScore score : allScores) {
            calculateAndSetScore(score);
            engagementScoreRepository.save(score);
        }
        log.info("Engagement scores updated for {} recipients", allScores.size());
    }

    /**
     * Scores as DTOs. Returning the entities made Jackson walk into the lazy {@code recipient} proxy after the
     * database session had closed, which failed with a 500.
     */
    @Transactional(readOnly = true)
    @Cacheable(CacheConfig.ENGAGEMENT_SCORES)
    public List<EngagementScoreResponse> getScores() {
        return engagementScoreRepository.findAll().stream()
                .map(s -> new EngagementScoreResponse(
                        s.getId(), s.getRecipient().getEmail(), s.getScore(), s.getCategory(),
                        s.getLastOpenAt(), s.getLastClickAt(), s.getCampaignsSent(), s.getCampaignsOpened(),
                        s.getCampaignsClicked(), s.getUpdatedAt()))
                .toList();
    }

    private void calculateAndSetScore(EngagementScore score) {
        int sent    = score.getCampaignsSent()    != null ? score.getCampaignsSent()    : 0;
        int opened  = score.getCampaignsOpened()  != null ? score.getCampaignsOpened()  : 0;
        int clicked = score.getCampaignsClicked() != null ? score.getCampaignsClicked() : 0;

        if (sent == 0) {
            score.setScore(BigDecimal.ZERO);
            score.setCategory("inactive");
            return;
        }

        Instant lastActivity = score.getLastClickAt() != null
                ? score.getLastClickAt() : score.getLastOpenAt();

        double recencyScore = 0.0;
        if (lastActivity != null) {
            long daysSince = Math.min(ChronoUnit.DAYS.between(lastActivity, Instant.now()), 90);
            recencyScore = Math.max(0, 1.0 - (daysSince / 90.0)) * 40.0;
        }

        double frequencyScore = Math.min((double) opened / sent, 1.0) * 30.0;
        double clickDepth = opened > 0 ? (double) clicked / opened : 0.0;
        double clickScore = Math.min(clickDepth, 1.0) * 30.0;

        double total = recencyScore + frequencyScore + clickScore;
        score.setScore(BigDecimal.valueOf(total).setScale(2, RoundingMode.HALF_UP));

        if      (total >= 70) score.setCategory("high");
        else if (total >= 40) score.setCategory("medium");
        else if (total  > 0 ) score.setCategory("low");
        else                  score.setCategory("inactive");
    }
}