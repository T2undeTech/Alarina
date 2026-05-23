package com.alarina.controller.dto;

import com.alarina.model.enums.InviteIntent;
import com.alarina.model.enums.InviteStatus;
import java.math.BigDecimal;
import java.time.Instant;

/**
 * Response payload for /api/invites/send, /inbox, /{id}/accept, /{id}/reject.
 */
public record TransactionInviteResponse(
        Long inviteId,
        Long senderId,
        String senderName,
        Long recipientId,
        String recipientName,
        String recipientIdentifier,
        String itemTitle,
        BigDecimal proposedAmount,
        InviteIntent intent,
        String message,
        InviteStatus status,
        Instant expiresAt,
        Instant acceptedAt,
        Instant rejectedAt,
        String rejectionReason,
        Instant createdAt
) {}