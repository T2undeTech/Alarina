package com.alarina.controller.dto;

import jakarta.validation.constraints.Size;

/**
 * Body for the confirm-receipt endpoint. The deliveryCode is required
 * when the transaction's mode is LOCAL_DISPATCH; the body may be omitted
 * for SELF_ARRANGED transactions.
 */
public record ConfirmReceiptRequest(
        @Size(max = 20) String deliveryCode
) {}