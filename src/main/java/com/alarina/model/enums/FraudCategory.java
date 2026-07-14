package com.alarina.model.enums;

/**
 * The kind of fraud being reported. Stored, not derived: the category is
 * intrinsic to the report (like a moderation action's type), and it cannot be
 * reliably reconstructed from free text later — so it is captured at filing or
 * lost.
 *
 * <p>Note what is deliberately absent: ordinary non-delivery. An item that
 * simply didn't arrive is a DISPUTE, not fraud, and the form says so.
 * NON_DELIVERY_SCAM is reserved for the took-the-money-never-intended-to-deliver
 * pattern — deception, not failure.
 */
public enum FraudCategory {

    /** Asked to pay outside escrow (bank transfer, cash, another app). */
    OFF_PLATFORM_PAYMENT,

    /** Took payment with no intention of ever delivering — deception, not a delayed shipment. */
    NON_DELIVERY_SCAM,

    /** Pretending to be someone else, or a business they are not. */
    IMPERSONATION,

    /** A deliberately fake or counterfeit item, misrepresented as genuine. */
    COUNTERFEIT_ITEM,

    /** Threats, coercion, or pressure to act outside the platform's protections. */
    THREATS_OR_COERCION,

    /** Anything else the reporter believes is deliberate deception. */
    OTHER
}