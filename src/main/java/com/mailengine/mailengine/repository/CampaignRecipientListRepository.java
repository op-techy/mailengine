package com.mailengine.mailengine.repository;

import com.mailengine.mailengine.entity.CampaignRecipientList;
import com.mailengine.mailengine.entity.CampaignRecipientListId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface CampaignRecipientListRepository extends JpaRepository<CampaignRecipientList, CampaignRecipientListId> {
    List<CampaignRecipientList> findByCampaignId(Long campaignId);

    /** How many campaigns send to the list (a list in use can't be deleted). */
    @Query("select count(c) from CampaignRecipientList c where c.id.recipientListId = :listId")
    long countCampaignsUsing(@Param("listId") Long listId);
}
