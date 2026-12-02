package com.mailengine.mailengine.worker;

import com.mailengine.mailengine.entity.Campaign;
import com.mailengine.mailengine.entity.enums.CampaignStatus;
import com.mailengine.mailengine.exception.ConflictException;
import com.mailengine.mailengine.repository.CampaignRepository;
import com.mailengine.mailengine.service.CampaignSendingService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ScheduledCampaignDispatcherTest {

    @Mock CampaignRepository campaignRepository;
    @Mock CampaignSendingService sendingService;
    @InjectMocks ScheduledCampaignDispatcher dispatcher;

    @Test
    void dueCampaignsAreSentAndOneThatFailsIsMarkedFailedWithoutStoppingTheOthers() {
        when(campaignRepository.findByStatusAndScheduledAtLessThanEqual(eq(CampaignStatus.scheduled), any(Instant.class)))
                .thenReturn(List.of(campaign(1L), campaign(2L), campaign(3L)));
        doAnswer(call -> {
            if (call.<Long>getArgument(0) == 2L) throw new ConflictException("No eligible recipients");
            return null;
        }).when(sendingService).sendCampaign(anyLong());

        int started = dispatcher.dispatchDueCampaigns();

        assertThat(started).isEqualTo(2);
        verify(sendingService).sendCampaign(1L);
        verify(sendingService).sendCampaign(3L);
        verify(sendingService).markScheduledCampaignFailed(2L);
        verify(sendingService, never()).markScheduledCampaignFailed(1L);
    }

    @Test
    void onlyCampaignsDueByNowAreAskedFor() {
        Instant before = Instant.now();
        when(campaignRepository.findByStatusAndScheduledAtLessThanEqual(any(), any())).thenReturn(List.of());

        assertThat(dispatcher.dispatchDueCampaigns()).isZero();

        verify(campaignRepository).findByStatusAndScheduledAtLessThanEqual(eq(CampaignStatus.scheduled),
                argThat(t -> !t.isBefore(before) && !t.isAfter(Instant.now())));
    }

    private static Campaign campaign(long id) {
        Campaign c = new Campaign();
        c.setId(id);
        return c;
    }
}
