package com.alarina.controller.dto;

import com.alarina.model.enums.DisputeOutcome;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public record DisputeResolveRequest(
        @NotNull DisputeOutcome outcome,
        @Size(max = 2000) String notes,
        @DecimalMin("0.0") BigDecimal partialRefundAmount
) {}