package com.alarina.model.enums;

/**
 * The finite-state-machine status of a transaction. A transaction moves
 * through these states in a controlled order — the service layer (Phase
 * 4.3) enforces which transitions are legal.
 *
 * <p>Happy path:
 * INITIATED → ACCEPTED → PAID → DISPATCHED → DELIVERED → COMPLETED
 *
 * <p>Branch points:
 * - Seller rejects an INITIATED transaction       → REJECTED
 * - Buyer cancels before dispatch                 → CANCELLED
 * - Buyer raises a dispute after delivery          → DISPUTED
 * - A dispute resolves                            → COMPLETED or REFUNDED
 */
public enum TransactionStatus {
    INITIATED,    // buyer created it; awaiting seller's response
    ACCEPTED,     // seller agreed; awaiting buyer payment
    REJECTED,     // seller declined
    PAID,         // buyer paid into escrow; awaiting dispatch
    DISPATCHED,   // seller sent the goods
    DELIVERED,    // goods received; inspection window running
    COMPLETED,    // funds released to seller; transaction closed
    CANCELLED,    // cancelled before dispatch
    DISPUTED,     // a dispute is open
    REFUNDED      // buyer refunded; transaction closed
}