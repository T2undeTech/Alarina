package com.alarina.service.paystack;

/**
 * The result of POST /transferrecipient: the recipient_code payouts transfer to,
 * plus the resolved name Paystack stored for it.
 */
public record PaystackRecipient(String recipientCode, String name) {
}