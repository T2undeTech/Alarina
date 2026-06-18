package com.alarina.model.enums;

/**
 * The buyer's structured dispute reason (obs 9). Replaces a free-text-only
 * reason with a required category so the system knows whether the item reached
 * the buyer — which drives Confirm-Receipt visibility (obs 4). A free-text
 * detail still accompanies it (the specifics the admin adjudicates on); this
 * enum is the machine-readable signal layered on top.
 *
 * <p>Buyer-raised disputes only. Seller-raised disputes (grounds: "buyer won't
 * confirm") and legacy disputes carry a null reasonType, which downstream
 * treats as "no delivered-signal" — the pre-obs-9 behaviour.
 */
public enum DisputeReasonType {
    NOT_DELIVERED,               // never arrived — may still arrive during a hold
    DELIVERED_DAMAGED,           // arrived, but damaged
    DELIVERED_NOT_AS_DESCRIBED,  // arrived, but wrong / not as described
    DELIVERED_INCOMPLETE;        // arrived, but missing parts/items

    /**
     * Whether this reason implies the item reached the buyer. The single source
     * of truth for delivered-or-not (derived, never stored — a boolean column
     * could drift from the reason). Drives obs-4 Confirm-Receipt visibility: a
     * NOT_DELIVERED dispute may still see the item arrive (the obs-13 hold path),
     * so confirm stays available; the delivered-* reasons mean it's already in
     * hand, so there is nothing to receive.
     */
    public boolean impliesDelivered() {
        return this != NOT_DELIVERED;
    }
}