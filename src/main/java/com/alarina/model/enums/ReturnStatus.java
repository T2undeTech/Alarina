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
 */
public enum ReturnStatus {
    REQUESTED,
    ACCEPTED,
    REJECTED,
    IN_TRANSIT,
    COMPLETED,
    ESCALATED
}