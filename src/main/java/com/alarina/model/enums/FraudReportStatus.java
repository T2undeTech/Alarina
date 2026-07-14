package com.alarina.model.enums;

/**
 * Where a fraud report stands.
 *
 * <p>Deliberately NEUTRAL at the terminal: there is one closed state, not a
 * dismissed-vs-actioned pair. That split would itself leak whether moderation
 * happened to the reported user — which is the reported user's business, not the
 * reporter's. The reporter learns that their report was reviewed and closed;
 * never what was (or wasn't) done to the other party.
 */
public enum FraudReportStatus {

    /** Filed, awaiting an admin. */
    OPEN,

    /** An admin has picked it up. */
    UNDER_REVIEW,

    /**
     * Reviewed and closed. Says nothing about the outcome, by design — see the
     * class note. Any moderation actually taken is notified to the reported user
     * through the moderation machinery, not through this status.
     */
    CLOSED
}