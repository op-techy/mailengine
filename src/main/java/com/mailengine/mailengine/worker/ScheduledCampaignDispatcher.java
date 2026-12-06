package com.mailengine.mailengine.worker;

import com.mailengine.mailengine.entity.Campaign;
import com.mailengine.mailengine.entity.enums.CampaignStatus;
import com.mailengine.mailengine.repository.CampaignRepository;
import com.mailengine.mailengine.service.CampaignSendingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Sends scheduled campaigns once their time arrives. Before this, scheduling only set the status: nothing
 * ever read {@code scheduled_at}, so scheduled campaigns were never sent.
 *
 * <p>{@code scheduled_at} is an exact instant (UTC); the campaign's timezone is only for display.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ScheduledCampaignDispatcher {

    private final CampaignRepository campaignRepository;
    private final CampaignSendingService campaignSendingService;

    /**
     * Starts every scheduled campaign that is due. One that can't be sent (no eligible recipients or no template,
     * say) is marked failed, so it isn't retried every minute.
     *
     * @return how many campaigns were started
     */
    @Scheduled(fixedDelayString = "${app.scheduling.check-ms:60000}")
    public int dispatchDueCampaigns() {
        int started = 0;
        for (Campaign due : campaignRepository.findByStatusAndScheduledAtLessThanEqual(
                CampaignStatus.scheduled, Instant.now())) {
            try {
                campaignSendingService.sendCampaign(due.getId());
                started++;
                log.info("Scheduled campaign {} started", due.getId());
            } catch (RuntimeException e) {
                log.warn("Scheduled campaign {} could not be sent: {}", due.getId(), e.getMessage());
                campaignSendingService.markScheduledCampaignFailed(due.getId());
            }
        }
        return started;
    }
}
