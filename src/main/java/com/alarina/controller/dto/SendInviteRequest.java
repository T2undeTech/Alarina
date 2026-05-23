package com.alarina.controller.dto;

import com.alarina.model.enums.InviteIntent;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * Request body for POST /api/invites/send.
 *
 * @param recipientIdentifier  Email or phone number of an existing registered user.
 * @param itemTitle            Optional item preview.
 * @param proposedAmount       Optional proposed transaction amount.
 * @param intent               Optional — which side the sender wants to play.
 * @param message              Optional personal note.
 */
public record SendInviteRequest(
        @NotBlank @Size(max = 100) String recipientIdentifier,
        @Size(max = 200) String itemTitle,
        @DecimalMin("0.01") BigDecimal proposedAmount,
        InviteIntent intent,
        @Size(max = 500) String message
) {}