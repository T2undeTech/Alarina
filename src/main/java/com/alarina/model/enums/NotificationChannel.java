package com.alarina.model.enums;

/**
 * How a notification is delivered to its recipient.
 *
 * <p>IN_APP — shown inside the Alarina web interface.
 * <p>EMAIL  — sent to the user's email address.
 * <p>SMS    — sent as a text message to the user's phone.
 */
public enum NotificationChannel {
    IN_APP,
    EMAIL,
    SMS
}