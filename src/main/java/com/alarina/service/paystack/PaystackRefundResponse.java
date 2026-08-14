package com.alarina.service.paystack;

import java.math.BigDecimal;

/**
 * The result of a Create Refund POST. Field 1 is Paystack's NUMERIC refund id
 * (the Create Refund response has no refund_reference — that string appears only
 * later on the refund webhook, and is a different value). Amount is Naira; status
 * is the adapter's canonical form.
 */
public record PaystackRefundResponse(
        String paystackRefundId,
        String status,
        BigDecimal amount
) {}