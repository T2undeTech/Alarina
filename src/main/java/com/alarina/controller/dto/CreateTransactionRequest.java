package com.alarina.controller.dto;

import com.alarina.model.enums.DeliveryMode;
import jakarta.validation.constraints.Future;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Payload for buyer-initiated transaction creation. All fields are
 * validated by Spring Bean Validation at the controller boundary;
 * service-layer guards in TransactionValidationService re-check the
 * domain-level rules (amount range, KYC state, etc.).
 *
 * <p>The deliveryDeadline field is new in S3.0 per thesis §3.10.1:
 * "VALIDATE deadline >= LocalDate.now().plusDays(1)". @Future enforces
 * strictly-future dates, i.e., tomorrow or later, on the LocalDate type.
 */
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
        DeliveryMode deliveryMode,

        @NotNull
        @Future(message = "Delivery deadline must be at least tomorrow")
        LocalDate deliveryDeadline
) {}