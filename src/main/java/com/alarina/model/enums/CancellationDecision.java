package com.alarina.model.enums;

/**
 * The lifecycle of a mutual cancellation request.
 *
 * <p>A request begins PENDING. The counterparty either ACCEPTED it (the
 * transaction is cancelled and the buyer refunded in full) or DECLINED it
 * (the requester's only remaining lever is a dispute). The requester may
 * instead WITHDRAWN their own request before the counterparty acts. The
 * scheduled monitor marks a request AUTO_DECLINED once it has sat
 * unanswered past the response window.
 *
 * <p>Only PENDING is "active": it freezes the transaction (blocks the
 * seller's dispatch) and is mutually exclusive with disputes. The other
 * four are terminal.
 */
public enum CancellationDecision {
    PENDING,
    ACCEPTED,
    DECLINED,
    WITHDRAWN,
    AUTO_DECLINED
}