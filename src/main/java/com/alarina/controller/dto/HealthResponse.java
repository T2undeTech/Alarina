package com.alarina.controller.dto;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Response body for {@code GET /api/health}.
 *
 * <p>Implemented as a Java record (Java 14+) for conciseness. Records are
 * immutable data carriers — Jackson serialises them as JSON objects using
 * the record's accessor methods. No getters/setters needed; no boilerplate.
 *
 * <p>The {@code escrowFeeRate} and {@code inspectionWindowHours} fields
 * surface live values from {@link com.alarina.config.EscrowConstants} so
 * a caller can verify the running configuration without log-diving.
 */
public record HealthResponse(
        String status,
        String application,
        String phase,
        Instant timestamp,
        BigDecimal escrowFeeRate,
        long inspectionWindowHours
) {
}