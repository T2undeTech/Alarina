package com.alarina.model.enums;

/**
 * The status of a single payment attempt against the payment gateway.
 *
 * <p>PENDING    — payment initiated with Paystack; awaiting confirmation.
 * <p>SUCCESSFUL — Paystack confirmed the charge; money received.
 * <p>FAILED     — the charge did not go through.
 * <p>ABANDONED  — the buyer started but never completed the payment.
 */
public enum PaymentStatus {
    PENDING,
    SUCCESSFUL,
    FAILED,
    ABANDONED
}