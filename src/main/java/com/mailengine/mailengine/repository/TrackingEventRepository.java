package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.TrackingEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface TrackingEventRepository extends JpaRepository<TrackingEvent, Long> {

    // Count all events of a specific type for a campaign (e.g. all opens)
    long countByCampaignIdAndEventType(Long campaignId, String eventType);

    // Count unique recipients who triggered a specific event type
    @Query("""
        SELECT COUNT(DISTINCT t.recipient.id)
        FROM TrackingEvent t
        WHERE t.campaign.id = :campaignId
        AND t.eventType = :eventType
    """)
    long countDistinctRecipientsByCampaignIdAndEventType(
            @Param("campaignId") Long campaignId,
            @Param("eventType") String eventType
    );

    // Fetch all events for a campaign of a specific type
    List<TrackingEvent> findByCampaignIdAndEventType(Long campaignId, String eventType);
}