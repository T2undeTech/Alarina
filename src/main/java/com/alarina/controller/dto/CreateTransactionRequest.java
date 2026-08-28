package com.alarina.controller.dto;

import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.PickupType;
import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Payload for buyer-initiated transaction creation. All fields are
 * validated by Spring Bean Validation at the controller boundary;
 * service-layer guards in TransactionValidationService re-check the
 * domain-level rules (amount range, KYC state, etc.).
 *
 * <p>The seller is identified by the email or phone the buyer searched for
 * (sellerIdentifier), not a seller account id — the buyer never sees the
 * seller directory. TransactionService resolves it to a verified, eligible
 * seller at create time (the authoritative re-resolve). On the invite-accept
 * path the seller is already known, so that path uses the core createTransaction
 * overload and leaves this field null.
 *
 * <p>The deliveryDeadline field is new in S3.0 (thesis §3.10.1). The
 * original rule required tomorrow-or-later; it is relaxed to
 * @FutureOrPresent so a buyer can choose same-day delivery (today or
 * later) on the LocalDate type.
 */
public record CreateTransactionRequest(

        @NotBlank(message = "Please choose a seller")
        @Size(max = 100, message = "Seller identifier must be at most 100 characters")
        String sellerIdentifier,

        @NotBlank(message = "Please enter an item title")
        @Size(max = 200, message = "Title must be at most 200 characters")
        String itemTitle,

        @NotBlank(message = "Please describe the item")
        @Size(max = 2000, message = "Description must be at most 2000 characters")
        String itemDescription,

        @NotNull(message = "Please enter the agreed amount")
        @DecimalMin(value = "1000.00", message = "The amount must be at least NGN 1,000")
        @DecimalMax(value = "10000000.00", message = "The amount must be at most NGN 10,000,000")
        BigDecimal agreedAmount,

        @NotNull(message = "Please choose a delivery mode")
        DeliveryMode deliveryMode,

        @NotNull(message = "Please choose a delivery deadline")
        @FutureOrPresent(message = "Delivery deadline cannot be in the past")
        LocalDate deliveryDeadline,

        @Size(max = 500, message = "Delivery address must be at most 500 characters")
        String deliveryAddress,

        // Pickup split: required when deliveryMode == PICKUP, must be absent
        // otherwise — a MODE-CONDITIONAL rule, so it lives in
        // TransactionService.createTransaction, not in bean validation.
        PickupType pickupType,

        @Size(max = 500, message = "Pickup location must be at most 500 characters")
        String pickupLocation
) {}