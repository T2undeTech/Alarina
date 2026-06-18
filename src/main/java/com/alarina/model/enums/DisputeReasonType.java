package com.alarina.model.enums;

public enum DisputeReasonType {
    NOT_DELIVERED,          // item never arrived — arrival still possible during a hold
    DELIVERED_DAMAGED,      // arrived, but damaged
    DELIVERED_NOT_AS_DESCRIBED, // arrived, but wrong/not as described
    DELIVERED_INCOMPLETE;   // arrived, but missing parts/items

    /** Whether this reason implies the item reached the buyer. Drives the
     *  Confirm-Receipt visibility (#4): a not-delivered dispute may still see
     *  the item arrive (the obs-13 hold path), so confirm stays available;
     *  the delivered-* reasons mean the item is already in hand, so there's
     *  nothing to "receive". */
    public boolean impliesDelivered() {
        return this != NOT_DELIVERED;
    }
}