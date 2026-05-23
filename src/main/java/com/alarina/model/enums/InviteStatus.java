package com.alarina.model.enums;

/**
 * Lifecycle states for a TransactionInvite.
 *
 * <ul>
 *   <li>PENDING — awaiting recipient action.</li>
 *   <li>ACCEPTED — recipient agreed; sender is notified. (Phase 5 may
 *       auto-create a Transaction from this.)</li>
 *   <li>REJECTED — recipient declined, optionally with a reason.</li>
 *   <li>EXPIRED — 72-hour deadline passed without action.</li>
 * </ul>
 */
public enum InviteStatus {
    PENDING,
    ACCEPTED,
    REJECTED,
    EXPIRED
}