package com.mailengine.mailengine.worker;

import com.mailengine.mailengine.entity.Campaign;
import com.mailengine.mailengine.entity.EmailQueue;
import com.mailengine.mailengine.service.EmailSender;
import com.mailengine.mailengine.service.TrackingUrls;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/** The worker's decisions, with the database steps (EmailQueueStore) and the email provider mocked. */
@ExtendWith(MockitoExtension.class)
class EmailSenderWorkerTest {

    @Mock EmailQueueStore store;
    @Mock EmailSender sender;
    EmailSenderWorker worker;

    private long nextId = 1;

    @BeforeEach
    void setUp() {
        worker = new EmailSenderWorker(store, sender, new TrackingUrls("https://mail.example.test"));
        ReflectionTestUtils.setField(worker, "batchSize", 20);
        lenient().when(store.stillEligible(any())).thenReturn(true);
    }

    @Test
    void emptyQueueDoesNothing() {
        when(store.claimBatch(20)).thenReturn(List.of());

        worker.processEmailBatch();

        verifyNoInteractions(sender);
        verify(store, never()).recordProgress(anyLong(), anyInt(), anyInt(), anyInt());
    }

    /** At 4 per second, 4 emails go straight away and the other 4 over the next second. */
    @Test
    void sendingIsCappedAtTheConfiguredRate() {
        worker.setRatePerSecond(4);
        when(store.claimBatch(20)).thenReturn(batch(1L, 1L, 1L, 1L, 1L, 1L, 1L, 1L));
        when(sender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn("id");

        long start = System.nanoTime();
        worker.processEmailBatch();
        long millis = (System.nanoTime() - start) / 1_000_000;

        assertThat(millis).isGreaterThanOrEqualTo(800);
        verify(store).recordProgress(1L, 8, 0, 0);
    }

    /**
     * The thread is interrupted, as when the app is stopping, during the first send. The flag is cleared afterwards so
     * it doesn't leak into the next test.
     */
    @Test
    void anInterruptedWorkerHandsTheRestOfTheBatchBack() {
        worker.setRatePerSecond(1);
        when(store.claimBatch(20)).thenReturn(batch(1L, 1L, 1L));
        when(sender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenAnswer(i -> {
            Thread.currentThread().interrupt();
            return "id";
        });

        worker.processEmailBatch();
        Thread.interrupted();

        verify(sender, times(1)).send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        verify(store).release(2L);
        verify(store).release(3L);
    }

    @Test
    void resultsAreCountedPerCampaign() {
        when(store.claimBatch(20)).thenReturn(batch(1L, 1L, 2L, 2L, 2L));
        when(sender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn("id");

        worker.processEmailBatch();

        verify(store).recordProgress(1L, 2, 0, 0);
        verify(store).recordProgress(2L, 3, 0, 0);
    }

    /** The failed email has attempts left. */
    @Test
    void failureThatWillBeRetriedIsNotCounted() {
        when(store.claimBatch(20)).thenReturn(batch(1L, 1L));
        when(sender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(null, "id");
        when(store.markFailed(anyLong(), anyString())).thenReturn(false);

        worker.processEmailBatch();

        verify(store).recordProgress(1L, 1, 0, 0);
    }

    @Test
    void finalFailureIsCounted() {
        when(store.claimBatch(20)).thenReturn(batch(1L));
        when(sender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn(null);
        when(store.markFailed(anyLong(), anyString())).thenReturn(true);

        worker.processEmailBatch();

        verify(store).recordProgress(1L, 0, 1, 0);
    }

    @Test
    void senderThatThrowsIsTreatedAsAFailedAttempt() {
        when(store.claimBatch(20)).thenReturn(batch(1L, 1L));
        when(sender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap()))
                .thenThrow(new IllegalStateException("network down")).thenReturn("id");

        worker.processEmailBatch();

        verify(store).markFailed(eq(1L), anyString());
        verify(store).markSent(2L, "id");
    }

    /**
     * Campaign 1 is paused after its first email. The worker asks once whether it is paused and remembers the answer
     * for the rest of the batch.
     */
    @Test
    void pauseMidBatchHandsTheRestBackAndOtherCampaignsCarryOn() {
        List<EmailQueue> batch = batch(1L, 1L, 1L, 2L);
        when(store.claimBatch(20)).thenReturn(batch);
        when(store.isPaused(1L)).thenReturn(false, true);
        when(store.isPaused(2L)).thenReturn(false);
        when(sender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn("id");

        worker.processEmailBatch();

        verify(store).markSent(1L, "id");
        verify(store).release(2L);
        verify(store).release(3L);
        verify(store).markSent(4L, "id");
        verify(store, times(2)).isPaused(1L);
        verify(store).recordProgress(1L, 1, 0, 0);
        verify(store).recordProgress(2L, 1, 0, 0);
    }

    /** The second recipient unsubscribed after the campaign was queued. */
    @Test
    void recipientWhoOptedOutSinceQueueingIsSkippedNotSent() {
        List<EmailQueue> batch = batch(1L, 1L, 1L);
        when(store.claimBatch(20)).thenReturn(batch);
        when(store.stillEligible(batch.get(1))).thenReturn(false);
        when(sender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn("id");

        worker.processEmailBatch();

        verify(sender, times(2)).send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap());
        verify(store).markSkipped(eq(2L), anyString());
        verify(store, never()).markSent(eq(2L), anyString());
        verify(store).recordProgress(1L, 2, 0, 1);
    }

    @Test
    void campaignEmailsCarryOneClickUnsubscribeHeaders() {
        List<EmailQueue> batch = batch(1L);
        batch.get(0).setUnsubToken("tok-123");
        when(store.claimBatch(20)).thenReturn(batch);
        when(sender.send(anyString(), anyString(), anyString(), anyString(), anyString(), anyMap())).thenReturn("id");

        worker.processEmailBatch();

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, String>> headers = ArgumentCaptor.forClass(Map.class);
        verify(sender).send(anyString(), anyString(), anyString(), anyString(), anyString(), headers.capture());
        assertThat(headers.getValue()).containsEntry(
                        "List-Unsubscribe", "<https://mail.example.test/track/unsubscribe/tok-123>")
                .containsEntry("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
    }

    private List<EmailQueue> batch(Long... campaignIds) {
        List<EmailQueue> batch = new ArrayList<>();
        for (Long campaignId : campaignIds) {
            Campaign c = new Campaign();
            c.setId(campaignId);
            EmailQueue q = new EmailQueue();
            q.setId(nextId++);
            q.setCampaign(c);
            q.setToEmail("to@x.test");
            q.setFromName("Team");
            q.setFromEmail("team@x.test");
            q.setSubjectLine("Hi");
            q.setHtmlContent("<p>hi</p>");
            batch.add(q);
        }
        return batch;
    }
}
