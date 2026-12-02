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

    // Returns a paginated list of campaigns, optionally filtered by status
    // GET /api/campaigns?status=sent&page=0&size=20
    @GetMapping
    public ResponseEntity<Page<CampaignResponse>> getCampaigns(
            @RequestParam(required = false) CampaignStatus status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size
    ) {
        Long accountId = 1L; // TODO: replace with authenticated user's account once auth is wired
        Pageable pageable = PageRequest.of(page, size, Sort.by("createdAt").descending());
        return ResponseEntity.ok(campaignService.getCampaigns(status, pageable));
    }

    // Returns the full details of a single campaign including stats
    // GET /api/campaigns/{id}
    @GetMapping("/{id}")
    public ResponseEntity<CampaignResponse> getCampaignById(@PathVariable Long id) {
        return ResponseEntity.ok(campaignService.getCampaignById(id));
    }

    // Creates a new campaign with status DRAFT
    // POST /api/campaigns
    @PostMapping
    public ResponseEntity<CampaignResponse> createCampaign(
            @Valid @RequestBody CampaignRequest request
    ) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(campaignService.createCampaign(request));
    }

    // Updates an existing draft campaign
    // PUT /api/campaigns/{id}
    @PutMapping("/{id}")
    public ResponseEntity<CampaignResponse> updateCampaign(
            @PathVariable Long id,
            @Valid @RequestBody CampaignRequest request
    ) {
        return ResponseEntity.ok(campaignService.updateCampaign(id, request));
    }

    // Schedules a draft campaign for a future send date
    // POST /api/campaigns/{id}/schedule
    @PostMapping("/{id}/schedule")
    public ResponseEntity<CampaignResponse> scheduleCampaign(
            @PathVariable Long id,
            @Valid @RequestBody CampaignScheduleRequest request
    ) {
        return ResponseEntity.ok(campaignService.scheduleCampaign(id, request));
    }

    // Permanently deletes a draft campaign
    // DELETE /api/campaigns/{id}
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteCampaign(@PathVariable Long id) {
        campaignService.deleteCampaign(id);
        return ResponseEntity.noContent().build();
    }

    // ─────────────────────────────────────────────────────────────
    // SENDING
    // ─────────────────────────────────────────────────────────────

    // Triggers the full send pipeline for a campaign.
    // This personalises every email, loads them into the queue,
    // and sets the campaign status to SENDING.
    // The worker picks them up automatically within 3 seconds.
    // POST /api/campaigns/{id}/send
    @PostMapping("/{id}/send")
    public ResponseEntity<Map<String, String>> sendCampaign(@PathVariable Long id) {
        campaignSendingService.sendCampaign(id);
        return ResponseEntity.ok(Map.of("message", "Campaign is being sent"));
    }

    // Sends a preview email to one or more test addresses.
    // Merge tags show as placeholders like [First Name].
    // Does NOT affect campaign status or the queue.
    // POST /api/campaigns/{id}/test
    // Body: { "testEmails": ["you@example.com"] }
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

    // Returns live sending progress — frontend polls this every 3-5s
    // while the campaign is sending to update the progress bar.
    // GET /api/campaigns/{id}/job-status
    @GetMapping("/{id}/job-status")
    public ResponseEntity<JobStatusResponse> getJobStatus(@PathVariable Long id) {
        return ResponseEntity.ok(campaignSendingService.getJobStatus(id));
    }

    // ─────────────────────────────────────────────────────────────
    // PAUSE AND RESUME
    // ─────────────────────────────────────────────────────────────

    // Pauses a sending campaign — the worker stops after its current batch
    // POST /api/campaigns/{id}/pause
    @PostMapping("/{id}/pause")
    public ResponseEntity<Map<String, String>> pauseCampaign(@PathVariable Long id) {
        campaignSendingService.pauseCampaign(id);
        return ResponseEntity.ok(Map.of("message", "Sending paused"));
    }

    // Resumes a paused campaign — the worker picks up remaining emails
    // POST /api/campaigns/{id}/resume
    @PostMapping("/{id}/resume")
    public ResponseEntity<Map<String, String>> resumeCampaign(@PathVariable Long id) {
        campaignSendingService.resumeCampaign(id);
        return ResponseEntity.ok(Map.of("message", "Sending resumed"));
    }

    // ─────────────────────────────────────────────────────────────
    // INNER DTO
    // ─────────────────────────────────────────────────────────────

    // Request body for the test send endpoint.
    // A Java record keeps it concise — no need for a separate file.
    record TestEmailRequest(
            @NotEmpty List<@NotBlank @Email String> testEmails
    ) {}
}