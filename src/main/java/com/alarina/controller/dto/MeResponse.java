package com.alarina.controller.dto;

public record MeResponse(
        Long userId,
        String email,
        String fullName,
        String phoneNumber,
        String role,
        String kycStatus,
        boolean enabled
) {}