package com.alarina.model.enums;

/**
 * The lifecycle of a seller payout (a Paystack transfer of the seller's net
 * proceeds at transaction completion).
 *
 * <p>Lifecycle: PENDING_SELLER_SETUP -> QUEUED -> PENDING -> SUCCESSFUL/FAILED.
 *
 * <ul>
 *   <li>PENDING_SELLER_SETUP - the transaction completed but the seller had no
 *       payout recipient yet, so nothing is queued. The Payout is parked here
 *       (holding the amount owed) until the seller adds a bank account, at which
 *       point the bank-account confirm handler flips it to QUEUED (snapshotting
 *       the fresh recipient code). This is the no-recipient hold; the flip is the
 *       release. Completion must never be blocked on the seller's bank setup (the
 *       path includes the automatic auto-release monitor), so we complete and
 *       hold.</li>
 *   <li>QUEUED - a recipient exists (at completion, or added later) and the
 *       payout is awaiting the sweep's transfer initiation. The sweep selects
 *       ONLY QUEUED payouts. No Paystack call has been made yet.</li>
 *   <li>PENDING - the sweep has initiated the transfer with Paystack (a real
 *       transfer reference is persisted) and it is awaiting the
 *       transfer.success/transfer.failed webhook. The webhook is the source of
 *       truth (mirrors funding).</li>
 *   <li>SUCCESSFUL - the transfer.success webhook confirmed the money reached
 *       the seller.</li>
 *   <li>FAILED - the transfer.failed webhook, or a non-retryable initiate
 *       rejection (e.g. Paystack's transfer_unavailable / a bad recipient) - the
 *       money did not reach the seller. The transaction stays COMPLETED (the sale
 *       is done). FAILED IS NOT A CLOSED CASE: it is an UNSETTLED DEBT still owed
 *       to the seller. It is always requeueable - an admin (or, v1, a documented
 *       SQL flip) sets FAILED -> QUEUED once the blocker is resolved (e.g. the
 *       Paystack account is upgraded to allow transfers), and the sweep re-sends.
 *       This is safe by construction: the reference was either never accepted, or
 *       Paystack's same-reference idempotency returns the existing transfer on
 *       re-send - so requeuing never double-pays.</li>
 * </ul>
 */
public enum PayoutStatus {
    PENDING_SELLER_SETUP,
    QUEUED,
    PENDING,
    SUCCESSFUL,
    FAILED
}