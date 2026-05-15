package com.alarina.model.enums;

/**
 * The role of a user account in Alarina. A user has exactly one role.
 *
 * <p>BUYER  — initiates transactions, pays into escrow, confirms receipt.
 * <p>SELLER — accepts transactions, dispatches goods, receives payout.
 * <p>ADMIN  — resolves disputes, manages users, oversees the platform.
 *
 * <p>Stored in the database as a string (e.g. "BUYER") rather than an
 * ordinal integer — see the @Enumerated(EnumType.STRING) annotation on
 * the User.role field. String storage means reordering or inserting enum
 * values later will not corrupt existing rows.
 */
public enum UserRole {
    BUYER,
    SELLER,
    ADMIN
}