package com.alarina.controller.dto;

import java.math.BigDecimal;
import java.time.Instant;

public record TransactionView(
        Long transactionId,
        Long buyerId,
        String buyerName,
        Long sellerId,
        String sellerName,
        String itemTitle,
        String itemDescription,
        BigDecimal agreedAmount,
        String status,
        String deliveryMode,
        BigDecimal buyerFee,
        BigDecimal sellerFee,
        BigDecimal totalFee,
        Instant acceptedAt,
        Instant paidAt,
        Instant dispatchedAt,
        Instant deliveredAt,
        Instant completedAt,
        Instant createdAt,
        Instant updatedAt
) {}