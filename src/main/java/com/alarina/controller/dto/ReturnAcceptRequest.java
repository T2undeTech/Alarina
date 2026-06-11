package com.alarina.controller.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * What the seller submits to accept a return: the address the buyer should
 * ship the item back to (amended Stage 3b — the buyer is the shipper, so
 * carrier details moved to ship-time; see ReturnShipRequest).
 */
public record ReturnAcceptRequest(
        @NotBlank @Size(max = 500) String returnAddress
) {}