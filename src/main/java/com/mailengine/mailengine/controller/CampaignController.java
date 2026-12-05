package com.mailengine.mailengine.controller;

import com.mailengine.mailengine.dto.request.CampaignRequest;
import com.mailengine.mailengine.dto.request.CampaignScheduleRequest;
import com.mailengine.mailengine.dto.response.JobStatusResponse;
import com.mailengine.mailengine.dto.response.CampaignResponse;
import com.mailengine.mailengine.entity.enums.CampaignStatus;
import com.mailengine.mailengine.service.CampaignSendingService;
import com.mailengine.mailengine.service.CampaignService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/campaigns")
@RequiredArgsConstructor
public class CampaignController {

    private final CampaignService campaignService;
    private final CampaignSendingService campaignSendingService;

    // ─────────────────────────────────────────────────────────────
    // CRUD
    // ─────────────────────────────────────────────────────────────

    /** A page of campaigns, newest first, optionally filtered by status. */
    @GetMapping
    public ResponseEntity<Page<CampaignResponse>> getCampaigns(
            @RequestParam(required = false) CampaignStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        return ResponseEntity.ok(campaignService.getCampaigns(status, pageable));
    }

    @GetMapping("/{id}")
    public ResponseEntity<CampaignResponse> getCampaignById(@PathVariable Long id) {
        return ResponseEntity.ok(campaignService.getCampaignById(id));
    }

    /** Creates a campaign as a draft. */
    @PostMapping
    public ResponseEntity<CampaignResponse> createCampaign(
            @Valid @RequestBody CampaignRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(campaignService.createCampaign(request));
    }

    @PutMapping("/{id}")
    public ResponseEntity<CampaignResponse> updateCampaign(
            @PathVariable Long id,
            @Valid @RequestBody CampaignRequest request
    ) {
        return ResponseEntity.ok(campaignService.updateCampaign(id, request));
    }

    @PostMapping("/{id}/schedule")
    public ResponseEntity<CampaignResponse> scheduleCampaign(
            @PathVariable Long id,
            @Valid @RequestBody CampaignScheduleRequest request
    ) {
        return ResponseEntity.ok(campaignService.scheduleCampaign(id, request));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteCampaign(@PathVariable Long id) {
        campaignService.deleteCampaign(id);
        return ResponseEntity.noContent().build();
    }

    // ─────────────────────────────────────────────────────────────
    // SENDING
    // ─────────────────────────────────────────────────────────────

    /**
     * Personalises every email, loads them into the queue and sets the campaign to sending. The worker picks
     * them up on its next cycle, every {@code app.sending.delay-ms} (3 s by default).
     */
    @PostMapping("/{id}/send")
    public ResponseEntity<Map<String, String>> sendCampaign(@PathVariable Long id) {
        campaignSendingService.sendCampaign(id);
        return ResponseEntity.ok(Map.of("message", "Campaign is being sent"));
    }

    /**
     * Sends a preview to one or more test addresses, with merge tags shown as placeholders like [First Name].
     * The campaign's status and the queue are not touched.
     */
    @PostMapping("/{id}/test")
    public ResponseEntity<Map<String, String>> sendTestEmail(
            @PathVariable Long id,
            @Valid @RequestBody TestEmailRequest request
    ) {
        campaignSendingService.sendTestEmail(id, request.testEmails());
        return ResponseEntity.ok(Map.of("message", "Test email sent"));
    }

    // ─────────────────────────────────────────────────────────────
    // JOB STATUS
    // ─────────────────────────────────────────────────────────────

    /** Live sending progress, which the frontend polls every few seconds to update its progress bar. */
    @GetMapping("/{id}/job-status")
    public ResponseEntity<JobStatusResponse> getJobStatus(@PathVariable Long id) {
        return ResponseEntity.ok(campaignSendingService.getJobStatus(id));
    }

    // ─────────────────────────────────────────────────────────────
    // PAUSE AND RESUME
    // ─────────────────────────────────────────────────────────────

    /** Pauses a sending campaign. The worker checks before every email, so it stops mid-batch. */
    @PostMapping("/{id}/pause")
    public ResponseEntity<Map<String, String>> pauseCampaign(@PathVariable Long id) {
        campaignSendingService.pauseCampaign(id);
        return ResponseEntity.ok(Map.of("message", "Sending paused"));
    }

    /** Resumes a paused campaign: the worker picks up the emails it hasn't sent. */
    @PostMapping("/{id}/resume")
    public ResponseEntity<Map<String, String>> resumeCampaign(@PathVariable Long id) {
        campaignSendingService.resumeCampaign(id);
        return ResponseEntity.ok(Map.of("message", "Sending resumed"));
    }

    // ─────────────────────────────────────────────────────────────
    // INNER DTO
    // ─────────────────────────────────────────────────────────────

    /** Request body for the test send endpoint. */
    record TestEmailRequest(
            @NotEmpty List<@NotBlank @Email String> testEmails
    ) {}
}