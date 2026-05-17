package com.alarina.service.paystack;

import java.math.BigDecimal;

public record PaystackRefundResponse(
        String refundReference,
        String status,
        BigDecimal amount
) {}