package com.alarina.service.paystack;

import java.math.BigDecimal;
import java.time.Instant;

public record PaystackVerifyResponse(
        String status,
        String reference,
        BigDecimal amount,
        Instant paidAt,
        String channel
) {}