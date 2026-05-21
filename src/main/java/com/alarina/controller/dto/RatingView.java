package com.alarina.controller.dto;

import java.time.Instant;

public record RatingView(
        Long ratingId,
        Long transactionId,
        String transactionItemTitle,
        Long raterId,
        String raterName,
        Long rateeId,
        String rateeName,
        String direction,
        int score,
        String comment,
        Instant createdAt
) {}