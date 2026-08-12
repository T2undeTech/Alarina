package com.alarina.exception;

/**
 * A payment webhook/callback referenced a gateway reference that matches no
 * Payment row. This is a PERMANENT failure: no amount of retrying can make a
 * reference we never issued resolve, so the webhook handler maps it to HTTP 200
 * (stop Paystack retrying) plus an ERROR log for reconciliation — as distinct
 * from a transient failure (DB down, lock timeout), which returns 500 so
 * Paystack redelivers into the idempotent confirmPayment.
 */
public class PermanentPaymentException extends RuntimeException {

    public PermanentPaymentException(String message) {
        super(message);
    }

    public PermanentPaymentException(String message, Throwable cause) {
        super(message, cause);
    }
}