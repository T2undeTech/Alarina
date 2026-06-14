package com.alarina.model.enums;

/**
 * How the buyer ships an accepted return back to the seller — the
 * return-direction analogue of {@link DeliveryMode} for the forward leg.
 * The seller picks their preferred method when accepting the return; the
 * buyer's ship form branches on it (Standard Courier captures a courier +
 * tracking number; Local Dispatch captures rider details). Section 4.3
 * promotes this out of the old composite return-address string into a
 * typed, control-flow-driving field.
 *
 * <p>PICKUP has no return analogue here: a return is always shipped by the
 * buyer, so only the two carrier-based modes apply.
 */
public enum ReturnShippingMethod {
    STANDARD_COURIER,
    LOCAL_DISPATCH
}