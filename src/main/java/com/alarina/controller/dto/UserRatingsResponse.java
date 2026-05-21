package com.alarina.controller.dto;

import java.util.List;

public record UserRatingsResponse(
        Long userId,
        String userName,
        int totalRatings,
        Double averageScore,
        List<RatingView> ratings
) {}