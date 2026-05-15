package com.alarina.model.enums;

/**
 * The status of a physical movement of goods — used by BOTH manual
 * deliveries (forward: seller → buyer) and return logistics
 * (reverse: buyer → seller).
 *
 * <p>PENDING     — logistics record created; no carrier assigned yet.
 * <p>ASSIGNED    — a dispatch rider or bus driver has been assigned.
 * <p>IN_TRANSIT  — the carrier has picked up the goods.
 * <p>DELIVERED   — the goods reached their destination.
 * <p>FAILED      — the movement could not be completed.
 */
public enum LogisticsStatus {
    PENDING,
    ASSIGNED,
    IN_TRANSIT,
    DELIVERED,
    FAILED
}