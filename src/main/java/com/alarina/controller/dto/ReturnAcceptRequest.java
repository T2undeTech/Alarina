package com.alarina.controller.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * What the seller submits to accept a return: the address the buyer should
 * ship the item back to, a contact phone, and the preferred return shipping
 * method (Section 4.3 promoted phone/method out of the old composite address
 * string into typed fields). The buyer is the shipper, so carrier details move
 * to ship-time (see ReturnShipRequest). shippingMethod is the enum NAME
 * (STANDARD_COURIER / LOCAL_DISPATCH); the controller maps it via valueOf so a
 * bad value yields a clean validation error rather than a deserialization fault.
 */
public record ReturnAcceptRequest(
        @NotBlank @Size(max = 500) String returnAddress,
        @NotBlank @Size(max = 20) String contactPhone,
        @NotBlank @Size(max = 20) String shippingMethod
) {}