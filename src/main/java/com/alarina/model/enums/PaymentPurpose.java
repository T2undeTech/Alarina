package com.alarina.model.enums;

/**
 * What a Payment row is charging for.
 *
 * <p>FUNDING is the buyer's escrow-funding charge (item price + buyer fee) —
 * the original and, for legacy rows, the only kind. SELLER_PLATFORM_FEE is the
 * seller's platform-fee charge paid before dispatch (Phase 7 fee restructure).
 *
 * <p>A null purpose on an existing row is read as FUNDING everywhere: every
 * Payment created before this column existed is a funding charge, so the
 * absence of a value means FUNDING, never "unknown".
 */
public enum PaymentPurpose {
    FUNDING,
    SELLER_PLATFORM_FEE   // seller's 1% platform fee, charged at the dispatch step; user-facing name "platform fee"
}