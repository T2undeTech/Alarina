package com.alarina.controller.dto;

import com.alarina.model.enums.DeliveryMode;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Payload for buyer-initiated transaction creation. All fields are
 * validated by Spring Bean Validation at the controller boundary;
 * service-layer guards in TransactionValidationService re-check the
 * domain-level rules (amount range, KYC state, etc.).
 *
 * <p>The deliveryDeadline field is new in S3.0 (thesis §3.10.1). The
 * original rule required tomorrow-or-later; it is relaxed to
 * @FutureOrPresent so a buyer can choose same-day delivery (today or
 * later) on the LocalDate type.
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
        @FutureOrPresent(message = "Delivery deadline cannot be in the past")
        LocalDate deliveryDeadline,

        @Size(max = 500, message = "Delivery address must be at most 500 characters")
        String deliveryAddress
) {}