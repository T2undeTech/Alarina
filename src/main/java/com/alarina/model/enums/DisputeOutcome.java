package com.alarina.model.enums;

/**
 * The decision reached on a resolved dispute.
 *
 * <p>PENDING          — not yet decided (the value while status is OPEN/UNDER_REVIEW).
 * <p>FAVOUR_BUYER     — buyer is refunded.
 * <p>FAVOUR_SELLER    — funds are released to the seller.
 * <p>PARTIAL_REFUND   — a negotiated split between the parties.
 */
public enum DisputeOutcome {
    PENDING,
    FAVOUR_BUYER,
    FAVOUR_SELLER,
    PARTIAL_REFUND,
    CANCEL_REFUND,
    RESUME
}