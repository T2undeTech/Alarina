package com.alarina.service.paystack;

import java.math.BigDecimal;

/**
 * One refund as Paystack's List Refunds returns it, reduced to what the
 * stale-claim reconciler needs: Paystack's numeric refund id, the normalized
 * status, and the Naira amount. Boundary type - Paystack's wire shape does not
 * leak past PaystackService.
 */
public record PaystackRefundSummary(String paystackRefundId, String status, BigDecimal amount) {}