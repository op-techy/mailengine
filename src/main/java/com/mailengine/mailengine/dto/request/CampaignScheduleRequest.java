package com.mailengine.mailengine.dto.request;

import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * Request body for scheduling a campaign to be sent at a future date and time.
 * Sent by the frontend on:
 *   POST /api/campaigns/{id}/schedule
 *
 * Once scheduled, the campaign status changes to "scheduled" and a background
 * scheduler picks it up and triggers sending at the specified time.
 *
 * <p>{@code scheduledAt} must be in the future. {@code timezone} is an IANA identifier such as
 * {@code "Africa/Lagos"}, stored alongside {@code scheduledAt} so the scheduler can convert to the correct
 * UTC time.
 */
@Getter
@Setter
public class CampaignScheduleRequest {

    @NotNull
    @Future
    private Instant scheduledAt;

    @NotBlank
    private String timezone;
}