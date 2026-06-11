package com.alarina.controller.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * What the buyer submits when marking a return as shipped: the carrier they
 * engaged (amended Stage 3b — the buyer is the shipper in the return
 * direction). Cost is optional and recorded for reference only; settlement
 * happens out-of-band.
 */
public record ReturnShipRequest(
        @NotBlank @Size(max = 150) String carrierName,
        @NotBlank @Size(max = 20) String carrierPhone,
        @DecimalMin("0.0") BigDecimal cost
) {}