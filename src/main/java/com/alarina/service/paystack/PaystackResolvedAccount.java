package com.alarina.service.paystack;

/**
 * The result of GET /bank/resolve: the account name Paystack resolved for a
 * given account number + bank code. accountNumber echoes what was resolved.
 */
public record PaystackResolvedAccount(String accountNumber, String accountName) {
}