package com.alarina.model.enums;

/**
 * The category of a system event recorded in the audit log.
 *
 * <p>Kept deliberately broad — the audit log's free-text description
 * field carries the specifics. These categories make the log filterable.
 */
public enum AuditAction {
    USER_REGISTERED,
    USER_LOGIN,
    KYC_SUBMITTED,
    KYC_REVIEWED,
    TRANSACTION_CREATED,
    TRANSACTION_STATUS_CHANGED,
    PAYMENT_PROCESSED,
    REFUND_ISSUED,
    DISPUTE_RAISED,
    DISPUTE_RESOLVED,
    RETURN_REQUESTED,
    ADMIN_ACTION,
    SECURITY_EVENT
}