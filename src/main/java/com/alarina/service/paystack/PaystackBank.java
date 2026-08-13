package com.alarina.service.paystack;

/**
 * One Nigerian bank from Paystack's GET /bank list: a display name and the
 * numeric code used when resolving accounts and creating transfer recipients.
 */
public record PaystackBank(String name, String code) {
}