package com.alarina.controller.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public record ReturnProposeCostRequest(
        @NotNull @DecimalMin("0.0") BigDecimal cost,
        @Size(max = 500) String message
) {}