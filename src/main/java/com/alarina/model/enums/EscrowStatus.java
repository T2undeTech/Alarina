package com.alarina.model.enums;

/**
 * The status of the escrow holding for a transaction — tracks where the
 * buyer's money is in its lifecycle, independent of the transaction's
 * own status.
 *
 * <p>AWAITING_PAYMENT — escrow record created; no money received yet.
 * <p>HELD             — buyer's payment is in escrow, locked.
 * <p>RELEASED         — funds released to the seller.
 * <p>REFUNDED         — funds returned to the buyer.
 */
public enum EscrowStatus {
    AWAITING_PAYMENT,
    HELD,
    RELEASED,
    REFUNDED
}