package com.alarina.service.paystack;

import java.math.BigDecimal;

public record PaystackInitializeRequest(
        BigDecimal amount,
        String email,
        String reference,
        String callbackUrl
) {}