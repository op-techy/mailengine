package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.TrackingEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface TrackingEventRepository extends JpaRepository<TrackingEvent, Long> {

    long countByCampaignIdAndEventType(Long campaignId, String eventType);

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

    List<TrackingEvent> findByCampaignIdAndEventType(Long campaignId, String eventType);
}