package com.alarina.model.enums;

/**
 * The lifecycle status of a dispute case.
 *
 * <p>OPEN        — dispute raised; awaiting admin review.
 * <p>UNDER_REVIEW — an admin is actively investigating.
 * <p>DEFERRED    — an admin has put the case on hold (e.g. so an in-transit
 *                  item can arrive first); it carries a deferredUntil date and
 *                  must be resumed by an admin back to UNDER_REVIEW before any
 *                  decision is made.
 * <p>RESOLVED    — admin has issued a decision (see DisputeOutcome).
 * <p>CLOSED      — the dispute is fully concluded; no further action.
 */
public enum DisputeStatus {
    OPEN,
    UNDER_REVIEW,
    DEFERRED,
    RESOLVED,
    CLOSED
}