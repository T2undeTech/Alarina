package com.alarina.controller.dto;

public record RedactedUserView(
        Long userId,
        String email,
        String fullName,
        String phoneNumber,
        String role,
        String kycStatus,
        boolean enabled
) {}