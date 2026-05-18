package com.alarina.controller.dto;

import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * Carrier details supplied by the seller at dispatch time. Required when
 * the transaction's deliveryMode is LOCAL_DISPATCH; ignored (and the
 * whole body may be omitted) for SELF_ARRANGED transactions.
 *
 * <p>Fields are loosely validated here (length caps only); the service
 * layer enforces non-blank requirements based on the transaction's mode.
 */
public record DispatchRequest(
        @Size(max = 150) String carrierName,
        @Size(max = 20) String carrierPhone,
        @Size(max = 500) String deliveryAddress,
        BigDecimal cost
) {}