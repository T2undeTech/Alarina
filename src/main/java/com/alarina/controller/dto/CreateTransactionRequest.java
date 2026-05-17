package com.alarina.controller.dto;

import com.alarina.model.enums.DeliveryMode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public record CreateTransactionRequest(

        @NotNull
        Long sellerId,

        @NotBlank
        @Size(max = 200, message = "Title must be at most 200 characters")
        String itemTitle,

        @NotBlank
        @Size(max = 2000, message = "Description must be at most 2000 characters")
        String itemDescription,

        @NotNull
        BigDecimal agreedAmount,

        @NotNull
        DeliveryMode deliveryMode
) {}