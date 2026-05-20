package com.alarina.controller.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public record ReturnAcceptRequest(
        @NotBlank @Size(max = 150) String carrierName,
        @NotBlank @Size(max = 20) String carrierPhone,
        @NotNull @DecimalMin("0.0") BigDecimal cost
) {}