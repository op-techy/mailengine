package com.mailengine.mailengine.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * Incoming request body for creating or updating a campaign.
 * Sent by the frontend on:
 *   POST /api/campaigns        (create)
 *   PUT  /api/campaigns/{id}   (update)
 *
 * All fields are validated before the service layer processes them.
 * The backend never trusts the frontend to send clean data.
 *
 * <p>{@code name} is internal, seen only by the team; recipients see {@code subjectLine}, and {@code fromName}
 * and {@code fromEmail} as the sender. A recipient on more than one of {@code recipientListIds} gets the
 * campaign once: the sending pipeline removes duplicates across lists.
 */
@Getter
@Setter
public class CampaignRequest {

    @NotBlank
    @Size(max = 255)
    private String name;

    @NotBlank
    @Size(max = 500)
    private String subjectLine;

    @NotBlank
    @Size(max = 255)
    private String fromName;

    @NotBlank
    @Email
    private String fromEmail;

    private Long templateId;

    @NotEmpty
    private List<Long> recipientListIds;
}