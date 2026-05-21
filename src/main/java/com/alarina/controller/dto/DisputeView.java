package com.alarina.controller.dto;

import java.time.Instant;

public record DisputeView(
        Long disputeId,
        Long transactionId,
        String transactionItemTitle,
        Long raisedById,
        String raisedByName,
        Long resolvedById,
        String resolvedByName,
        String reason,
        String resolutionNotes,
        String status,
        String outcome,
        Instant resolvedAt,
        Instant createdAt,
        Instant updatedAt
) {}