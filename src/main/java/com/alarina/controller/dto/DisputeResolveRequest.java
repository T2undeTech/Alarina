package com.alarina.controller.dto;

import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.FaultType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * @param faultType  Attribution for FAVOUR_BUYER refunds — drives
 *                   conditional fee retention. Null defaults to
 *                   SELLER_FAULT (full refund — legacy behavior).
 */
public record DisputeResolveRequest(
        @NotNull DisputeOutcome outcome,
        @Size(max = 2000) String notes,
        @DecimalMin("0.0") BigDecimal partialRefundAmount,
        FaultType faultType
) {}