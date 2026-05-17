package com.alarina.controller.dto;

import java.math.BigDecimal;

public record FeeBreakdown(
        BigDecimal transactionAmount,
        BigDecimal buyerFee,
        BigDecimal sellerFee,
        BigDecimal totalFee,
        BigDecimal buyerTotalPayment,
        BigDecimal sellerNetReceipt
) {}