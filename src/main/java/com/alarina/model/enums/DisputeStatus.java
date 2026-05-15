package com.alarina.model.enums;

/**
 * The lifecycle status of a dispute case.
 *
 * <p>OPEN       — dispute raised; awaiting admin review.
 * <p>UNDER_REVIEW — an admin is actively investigating.
 * <p>RESOLVED   — admin has issued a decision (see DisputeOutcome).
 * <p>CLOSED     — the dispute is fully concluded; no further action.
 */
public enum DisputeStatus {
    OPEN,
    UNDER_REVIEW,
    RESOLVED,
    CLOSED
}