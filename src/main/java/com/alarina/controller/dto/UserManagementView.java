package com.alarina.controller.dto;

import java.time.Instant;

/**
 * One row on the admin User Management page. status is the single derived
 * label (Deactivated > Suspended > Restricted > Warned > Active), computed in
 * the controller from the user's real fields so the template stays simple.
 */
public record UserManagementView(
        Long id,
        String fullName,
        String email,
        String role,
        String status,
        String kycStatus,
        long transactionCount,
        Instant joinedAt
) {}