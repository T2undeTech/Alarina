package com.alarina.controller.dto;

public record RegisterResponse(
        Long userId,
        String email,
        String fullName,
        String role,
        String kycStatus
) {}