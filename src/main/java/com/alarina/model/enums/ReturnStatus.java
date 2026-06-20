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
    VOIDED
}