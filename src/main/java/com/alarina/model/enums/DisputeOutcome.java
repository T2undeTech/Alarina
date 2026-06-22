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
    RESUME,
    /**
     * Re-judgment outcome (#16b/report-window): the admin re-judged a seller's
     * wrong-item report on a mandated return and sided with the SELLER — the
     * buyer's return is rejected as bad-faith (wrong item sent back / worse
     * condition). Escrow flips HELD→RELEASED (seller keeps the proceeds), the
     * transaction completes, and the mandated return is VOIDED. The buyer loses
     * BOTH the refund and the item they returned. Only reachable in a
     * re-judgment context (reJudgmentOpenedAt != null); carries a mandatory
     * buyer note recording the thin-evidence judgment.
     */
    FAVOUR_SELLER_BAD_RETURN
}