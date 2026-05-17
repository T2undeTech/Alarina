package com.alarina.controller.dto;

import java.time.Instant;

public record KycSubmissionResponse(
        Long userId,
        String email,
        String fullName,
        String phoneNumber,
        String bvn,
        String nin,
        String kycStatus,
        Instant kycVerifiedAt
) {}