package com.alarina.controller.dto;

import java.time.Instant;

public record KycStatusResponse(
        Long userId,
        String email,
        String kycStatus,
        Instant kycVerifiedAt
) {}