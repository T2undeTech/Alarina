package com.alarina.model.enums;

/**
 * The status of a refund issued back to a buyer.
 *
 * <p>PENDING    — refund requested with Paystack; awaiting processing.
 * <p>PROCESSING — Paystack is processing the refund.
 * <p>COMPLETED  — the buyer has been refunded.
 * <p>FAILED     — the refund could not be completed.
 */
public enum RefundStatus {
    PENDING,
    PROCESSING,
    COMPLETED,
    FAILED
}