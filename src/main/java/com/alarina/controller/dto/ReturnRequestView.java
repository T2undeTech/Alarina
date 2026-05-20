package com.alarina.controller.dto;

import java.time.Instant;

public record ReturnRequestView(
        Long returnId,
        Long transactionId,
        Long buyerId,
        String buyerName,
        Long sellerId,
        String sellerName,
        String reason,
        String status,
        int negotiationRounds,
        Instant respondedAt,
        Instant completedAt,
        Instant createdAt,
        Instant updatedAt
) {}