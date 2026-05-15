package com.alarina.model.enums;

/**
 * The delivery status of a notification.
 *
 * <p>PENDING — created, not yet sent.
 * <p>SENT    — handed off to the channel (email server, SMS gateway, etc.).
 * <p>FAILED  — the channel rejected or could not deliver it.
 * <p>READ    — the recipient has seen it (primarily meaningful for IN_APP).
 */
public enum NotificationStatus {
    PENDING,
    SENT,
    FAILED,
    READ
}