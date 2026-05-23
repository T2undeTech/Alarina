package com.alarina.controller.dto;

import jakarta.validation.constraints.Size;

/**
 * Request body for POST /api/invites/{id}/reject. Reason is optional.
 */
public record RejectInviteRequest(
        @Size(max = 500) String reason
) {}