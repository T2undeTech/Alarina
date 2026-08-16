package com.alarina.controller.dto;

import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.PickupType;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.FutureOrPresent;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Request body for a buyer sending a transaction invite. Because the invite
 * materialises a real transaction when accepted (invite-as-draft), it carries
 * the FULL deal — the same field set as {@link CreateTransactionRequest} — with
 * the counterparty identified by email or phone (recipientIdentifier) instead of
 * a seller account id, since the recipient may not have an account yet.
 *
 * <p>Bean-validation mirrors CreateTransactionRequest exactly, so an invite that
 * passes here will also pass transaction creation at acceptance. The pickup /
 * delivery-address rules are MODE-CONDITIONAL and enforced in
 * InviteService.sendInPlatformInvite (not bean validation), identically to
 * TransactionService.createTransaction.
 *
 * @param recipientIdentifier Email or phone of the person being invited. May or
 *                            may not resolve to a registered user.
 * @param itemTitle           The item title (required).
 * @param itemDescription     The item description (required).
 * @param agreedAmount        The agreed price (required). Proposed until the
 *                            recipient accepts, agreed after — mapped to the
 *                            transaction's agreedAmount at acceptance.
 * @param deliveryMode        How the item will be delivered (required).
 * @param deliveryDeadline    The delivery deadline (required, today or later).
 * @param deliveryAddress     Required for courier and local-dispatch modes;
 *                            absent for pickup (service-checked).
 * @param pickupType          Required when deliveryMode is PICKUP; absent
 *                            otherwise (service-checked).
 * @param pickupLocation      Required when deliveryMode is PICKUP; absent
 *                            otherwise (service-checked).
 * @param message             Optional personal note from sender to recipient.
 */
public record SendInviteRequest(

        @NotBlank(message = "Please enter the recipient's email or phone number")
        @Size(max = 100, message = "Recipient identifier must be at most 100 characters")
        String recipientIdentifier,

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
        // otherwise — a MODE-CONDITIONAL rule, enforced in
        // InviteService.sendInPlatformInvite, not in bean validation (mirrors
        // CreateTransactionRequest).
        PickupType pickupType,

        @Size(max = 500, message = "Pickup location must be at most 500 characters")
        String pickupLocation,

        @Size(max = 500, message = "Message must be at most 500 characters")
        String message
) {}