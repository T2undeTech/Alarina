package com.alarina.model.enums;

/**
 * The category of a security event recorded in the audit log.
 *
 * <p>Scope rule: audit_logs records events that have no other durable
 * record in the system. Business events (transactions, disputes, KYC,
 * moderation) already have their own write-once homes and are NOT
 * duplicated here - one fact, one record.
 *
 * <p>A value exists here only if something in the codebase writes it.
 * Phases that wire new event types add their values then (e.g. Phase 7
 * adds payment events when the webhook handlers write them).
 */
public enum AuditAction {

    /** A successful authentication. Actor = the user who logged in. */
    USER_LOGIN,

    /**
     * A failed authentication attempt. Actor is NULL - nobody proved
     * who they were. The attempted email is in the description;
     * targetReference points at the account when the email matches one.
     */
    LOGIN_FAILED,

    /**
     * An authenticated user failed a secondary secret check: the
     * current-password gate on account changes, a delivery confirmation
     * code, or a return collection code. Distinct from LOGIN_FAILED,
     * which is an unauthenticated identity claim failing. The submitted
     * secret is never recorded.
     */
    VERIFICATION_FAILED,

    /**
     * Any other security-significant event, e.g. the startup seeder creating
     * an admin account, or an admin resetting a locked delivery/return code.
     * Actor is NULL for automatic events (per the system-actor rule);
     * admin-performed events carry the acting admin as the actor.
     */
    SECURITY_EVENT
}