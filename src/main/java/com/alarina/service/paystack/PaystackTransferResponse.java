package com.alarina.service.paystack;

import java.math.BigDecimal;

public record PaystackTransferResponse(
        String transferCode,
        String status,
        BigDecimal amount
) {}