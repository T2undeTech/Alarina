package com.alarina.model.enums;

/**
 * The status of a refund issued back to a buyer.
 *
 * <p>PENDING        — a refund is owed and recorded, not yet sent to Paystack.
 *                     The refund sweep picks up PENDING rows.
 * <p>INITIATING     — the sweep has CLAIMED this row and is about to POST (or is
 *                     mid-POST) to Paystack. The claim is taken in its own small
 *                     transaction BEFORE the HTTP call, so a crash mid-POST leaves
 *                     the row here, not at PENDING — and the sweep selects only
 *                     PENDING, so a claimed row is never double-POSTed on the
 *                     normal path. A row stranded here by a crash (POST succeeded
 *                     but the id was never stored) is recovered by the stale-claim
 *                     reconciler: after a threshold it is checked, amount-matched,
 *                     against Paystack's List Refunds and either adopted (found ->
 *                     PROCESSING) or reverted (none found -> PENDING).
 * <p>PROCESSING     — Paystack has accepted the refund; awaiting the
 *                     refund.processed / refund.failed webhook, which is the source
 *                     of truth for the terminal state.
 * <p>NEEDS_ATTENTION — Paystack ACCEPTED the refund but is stuck because it needs
 *                     the customer's bank details to continue. Distinct from
 *                     NEEDS_MANUAL: this is recoverable via Paystack's retry-refund
 *                     flow (supply the customer's account details). Surfaced, never
 *                     folded into PROCESSING, so a stuck refund is visible.
 * <p>COMPLETED      — Paystack confirmed the refund processed (webhook-confirmed).
 * <p>FAILED         — the refund could not be completed. This is money still owed
 *                     to the buyer: admins are notified and the refund is
 *                     requeueable — never a quietly-closed case.
 * <p>NEEDS_MANUAL   — terminal: this refund cannot proceed automatically and an
 *                     admin must settle or reconcile it by hand. Two ways in:
 *                     (1) no real Paystack charge exists to refund against (a
 *                     legacy/simulated-era transaction with no SUCCESSFUL Payment
 *                     bearing a real gateway reference) - never sent to /refund;
 *                     (2) reconciliation found an amount-divergent refund already
 *                     at Paystack for the charge - not adopted (adopting a wrong
 *                     amount, or requeueing it as FAILED, could double-refund).
 *                     Admins are notified in both cases.
 */
public enum RefundStatus {
    PENDING,
    INITIATING,
    PROCESSING,
    NEEDS_ATTENTION,
    COMPLETED,
    FAILED,
    NEEDS_MANUAL
}