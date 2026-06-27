package com.alarina.model.enums;

/**
 * The lifecycle status of a return request.
 *
 * <p>REQUESTED  — buyer has asked to return the item; awaiting seller response.
 * <p>ACCEPTED   — seller agreed to the return.
 * <p>REJECTED   — seller declined the return.
 * <p>IN_TRANSIT — the item is on its way back to the seller.
 * <p>COMPLETED  — the item is back with the seller; return concluded.
 * <p>ESCALATED  — the parties could not agree; handed to admin as a dispute.
 * <p>VOIDED     — an admin voided a stalled mandated return for buyer
 *                 non-performance; escrow stays with the seller (#16).
 * <p>SELLER_FORFEITED — an admin ruled the seller stonewalled return logistics
 *                 (never accepted/gave a return address); buyer keeps item AND
 *                 refund (Stage 2c hardening).
 */
public enum ReturnStatus {
    REQUESTED,
    ACCEPTED,
    REJECTED,
    IN_TRANSIT,
    COMPLETED,
    ESCALATED,
    /**
     * An admin voided a stalled mandated return for buyer non-performance
     * (#16): the buyer was ordered to return the item to receive their refund
     * but the system has no record they shipped, so the admin treats it as
     * non-performance — the mandated return is void, escrow stays released to
     * the seller, and the transaction stays COMPLETED. Distinct from REJECTED
     * (which means the seller declined a return at REQUESTED): VOIDED is a
     * later, admin-driven terminal on an already-accepted mandated return.
     */
    VOIDED,

    /**
     * Seller-side forfeiture terminal (Stage 2c hardening): an admin ruled that
     * the seller stonewalled the return logistics — never accepted the return /
     * never provided a return address, leaving the buyer stuck at REQUESTED —
     * after the seller had a real accept-or-contest window and either stayed
     * silent (willful non-response) or contested without merit. Escrow is
     * REFUNDED to the buyer AND the buyer keeps the item: the system's only
     * punitive, non-zero-sum terminal.
     *
     * <p>This is the SELLER-side counterpart to VOIDED's BUYER-side forfeiture —
     * the two are a forfeiture pair, though the names don't telegraph it. The
     * symmetric naming would be BUYER_FORFEITED / SELLER_FORFEITED, but VOIDED is
     * shipped and read at many sites (dashboard badge, terminal alerts, the
     * bad-return path) plus the DB ENUM; renaming it would be churn on working
     * state. SELLER_FORFEITED is named for the PARTY (who loses), VOIDED for the
     * ACTION (what happened) — the asymmetry is the accepted cost of not churning
     * a shipped enum, and this note carries the pairing the names omit.
     */
    SELLER_FORFEITED
}