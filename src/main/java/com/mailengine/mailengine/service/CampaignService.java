package com.mailengine.mailengine.service;

import com.mailengine.mailengine.dto.request.CampaignRequest;
import com.mailengine.mailengine.dto.request.CampaignScheduleRequest;
import com.mailengine.mailengine.dto.response.CampaignResponse;
import com.mailengine.mailengine.entity.Campaign;
import com.mailengine.mailengine.entity.CampaignRecipientList;
import com.mailengine.mailengine.entity.CampaignRecipientListId;
import com.mailengine.mailengine.entity.RecipientList;
import com.mailengine.mailengine.entity.Template;
import com.mailengine.mailengine.entity.enums.CampaignStatus;
import com.mailengine.mailengine.exception.ResourceNotFoundException;
import com.mailengine.mailengine.repository.CampaignRecipientListRepository;
import com.mailengine.mailengine.repository.CampaignRepository;
import com.mailengine.mailengine.repository.RecipientListRepository;
import com.mailengine.mailengine.repository.TemplateRepository;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class CampaignService {

    private final CampaignRepository campaignRepository;
    private final TemplateRepository templateRepository;
    private final RecipientListRepository recipientListRepository;
    private final CampaignRecipientListRepository campaignRecipientListRepository;

    public Page<CampaignResponse> getCampaigns(CampaignStatus status, Pageable pageable) {
        if (status != null) {
            return campaignRepository.findByStatus(status, pageable).map(this::toResponse);
        }
        return campaignRepository.findAll(pageable).map(this::toResponse);
    }

    public CampaignResponse getCampaignById(Long id) {
        return toResponse(findOrThrow(id));
    }

    @Transactional
    public CampaignResponse createCampaign(CampaignRequest request) {
        Campaign campaign = new Campaign();
        applyRequest(campaign, request);
        campaign.setStatus(CampaignStatus.draft);

        // Set template
        if (request.getTemplateId() != null) {
            Template template = templateRepository.findById(request.getTemplateId())
                    .orElseThrow(() -> new ResourceNotFoundException("Template not found"));
            campaign.setTemplate(template);
        }

        campaign = campaignRepository.save(campaign);

        // Associate recipient lists
        if (request.getRecipientListIds() != null && !request.getRecipientListIds().isEmpty()) {
            Set<CampaignRecipientList> associations = new HashSet<>();
            for (Long listId : request.getRecipientListIds()) {
                RecipientList list = recipientListRepository.findById(listId)
                        .orElseThrow(() -> new ResourceNotFoundException("Recipient list not found: " + listId));

                CampaignRecipientList crl = new CampaignRecipientList();

                // Manually build and set the embedded ID
                CampaignRecipientListId crlId = new CampaignRecipientListId();
                crlId.setCampaignId(campaign.getId());
                crlId.setRecipientListId(list.getId());
                crl.setId(crlId);

                // Also set the relationships for consistency
                crl.setCampaign(campaign);
                crl.setRecipientList(list);

                associations.add(crl);
            }
            campaignRecipientListRepository.saveAll(associations);
        }

        return toResponse(campaign);
    }

    @Transactional
    public CampaignResponse updateCampaign(Long id, CampaignRequest request) {
        Campaign campaign = findOrThrow(id);
        if (campaign.getStatus() != CampaignStatus.draft) {
            throw new IllegalStateException("Campaign cannot be edited. Status: " + campaign.getStatus());
        }
        applyRequest(campaign, request);

        // Update template if provided
        if (request.getTemplateId() != null) {
            Template template = templateRepository.findById(request.getTemplateId())
                    .orElseThrow(() -> new ResourceNotFoundException("Template not found"));
            campaign.setTemplate(template);
        }

        return toResponse(campaignRepository.save(campaign));
    }

    @Transactional
    public CampaignResponse scheduleCampaign(Long id, CampaignScheduleRequest request) {
        Campaign campaign = findOrThrow(id);
        if (campaign.getStatus() != CampaignStatus.draft) {
            throw new IllegalStateException("Only draft campaigns can be scheduled.");
        }
        campaign.setScheduledAt(request.getScheduledAt());
        campaign.setTimezone(request.getTimezone());
        campaign.setStatus(CampaignStatus.scheduled);
        return toResponse(campaignRepository.save(campaign));
    }

    @Transactional
    public void deleteCampaign(Long id) {
        Campaign campaign = findOrThrow(id);
        if (campaign.getStatus() != CampaignStatus.draft) {
            throw new IllegalStateException("Only draft campaigns can be deleted.");
        }
        campaignRepository.delete(campaign);
    }

    private Campaign findOrThrow(Long id) {
        return campaignRepository.findById(id)
                .orElseThrow(() -> new EntityNotFoundException("Campaign not found: " + id));
    }

    private void applyRequest(Campaign campaign, CampaignRequest request) {
        campaign.setName(request.getName());
        campaign.setSubjectLine(request.getSubjectLine());
        campaign.setFromName(request.getFromName());
        campaign.setFromEmail(request.getFromEmail());
    }

    private CampaignResponse toResponse(Campaign campaign) {
        return CampaignResponse.builder()
                .id(campaign.getId())
                .name(campaign.getName())
                .subjectLine(campaign.getSubjectLine())
                .fromName(campaign.getFromName())
                .fromEmail(campaign.getFromEmail())
                .status(campaign.getStatus())
                .scheduledAt(campaign.getScheduledAt())
                .timezone(campaign.getTimezone())
                .sentAt(campaign.getSentAt())
                .createdAt(campaign.getCreatedAt())
                .totalRecipients(campaign.getTotalRecipients())
                .totalSent(campaign.getTotalSent())
                .totalDelivered(campaign.getTotalDelivered())
                .totalBounced(campaign.getTotalBounced())
                .totalOpened(campaign.getTotalOpened())
                .totalClicked(campaign.getTotalClicked())
                .totalComplained(campaign.getTotalComplained())
                .totalUnsubscribed(campaign.getTotalUnsubscribed())
                .build();
    }
}