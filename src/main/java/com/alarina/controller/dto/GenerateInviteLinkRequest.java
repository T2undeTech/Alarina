package com.alarina.controller.dto;

import jakarta.validation.constraints.Size;

/**
 * Optional request body for POST /api/invites/generate-link.
 * A blank body is fine — the note is purely optional context.
 */
public record GenerateInviteLinkRequest(
        @Size(max = 500) String note
) {}