package com.alarina.controller.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ReturnRequestCreate(
        @NotNull Long transactionId,
        @NotBlank @Size(max = 2000) String reason
) {}