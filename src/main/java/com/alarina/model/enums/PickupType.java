package com.alarina.model.enums;

/**
 * The kind of in-person handover for a PICKUP transaction — STRUCTURED
 * CAPTURE ONLY (pickup-split stage guardrail): recorded at creation so the
 * category exists as queryable historical data (it cannot be reconstructed
 * later from the free-text pickup location), but it deliberately gates,
 * refuses, and branches NOTHING today. Do not add behavior that reads this
 * enum without its own designed stage and a real consumer (trust rules,
 * differentiated flows, and stats are all explicitly deferred).
 *
 * <p>Nullable on the transaction: null means a pre-split legacy PICKUP row.
 * New PICKUP transactions must carry a value (enforced in
 * TransactionService.createTransaction, not here).
 */
public enum PickupType {
    /** Buyer collects at the seller's fixed premises (shop/store). */
    STORE,
    /** Parties meet at an agreed venue that is neither party's premises. */
    MEETUP
}