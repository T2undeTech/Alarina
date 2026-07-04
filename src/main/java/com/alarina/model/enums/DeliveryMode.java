package com.alarina.model.enums;

/**
 * How goods move from seller to buyer in a transaction.
 *
 * <p>Three modes, aligned with thesis design §3.6.1 and §3.10.1:
 *
 * <p>STANDARD_COURIER — formal courier service (GIG, Red Star, DHL, FedEx,
 * etc.) where the seller provides a tracking number at dispatch. Standard
 * path; no Mutual Consent gate.
 *
 * <p>LOCAL_DISPATCH — Alarina's bidirectional informal logistics mode:
 * interstate motor park bus drivers or commercial motorcycle dispatch
 * riders carry the goods. Replaces the tracking number with structured
 * driver details plus a system-generated Delivery Code that the recipient
 * enters on receipt. Both parties must complete the Mutual Consent
 * Requirement (consent flags on the Transaction entity) before the
 * transaction can be funded.
 *
 * <p>PICKUP — buyer collects the item in person from the seller. No
 * carrier involved; receipt is confirmed by the buyer's manual action
 * in the app. No Mutual Consent gate. Since the pickup split, PICKUP
 * carries two structured-capture companions on the Transaction —
 * pickupType (STORE/MEETUP) and pickupLocation — required for new
 * transactions, null on pre-split rows. They are capture-only and gate
 * nothing; every behavioral check keys on this enum value alone.
 */
public enum DeliveryMode {
    STANDARD_COURIER,
    LOCAL_DISPATCH,
    PICKUP
}