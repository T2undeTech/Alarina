package com.alarina.model.enums;

/**
 * The sender's intent in a transaction invite — describes which side
 * of a future transaction the sender wants to play.
 */
public enum InviteIntent {
    /** Sender wants to sell something to the recipient. */
    OFFER_TO_SELL,
    /** Sender wants to buy something from the recipient. */
    OFFER_TO_BUY
}