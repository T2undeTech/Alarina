package com.alarina.model.enums;

/**
 * How goods move from seller to buyer in a transaction.
 *
 * <p>SELF_ARRANGED — the parties handle logistics themselves (courier,
 * pickup, etc.); Alarina only holds the escrow.
 *
 * <p>LOCAL_DISPATCH — Alarina's Local Dispatch Mode: a dispatch rider or
 * bus driver carries the goods, and a Delivery Code must be entered to
 * confirm handover before funds are released.
 */
public enum DeliveryMode {
    SELF_ARRANGED,
    LOCAL_DISPATCH
}