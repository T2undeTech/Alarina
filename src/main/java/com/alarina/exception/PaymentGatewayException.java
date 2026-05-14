package com.alarina.exception;

/**
 * Thrown when a call to the external payment gateway (Paystack) fails.
 *
 * <p>Triggers include: Paystack API HTTP 5xx response, network timeout,
 * invalid webhook signature, amount mismatch beyond tolerance, refund
 * rejection, or unexpected response JSON shape.
 *
 * <p>Because this is a {@code RuntimeException}, throwing it inside any
 * {@code @Transactional} service method will cause Spring to roll back the
 * database transaction automatically — preventing half-finished states such
 * as "the escrow record says paid, but Paystack never confirmed the charge".
 *
 * <p>Mapped to HTTP 502 Bad Gateway by the global exception handler.
 */
public class PaymentGatewayException extends RuntimeException {

    public PaymentGatewayException(String message) {
        super(message);
    }

    public PaymentGatewayException(String message, Throwable cause) {
        super(message, cause);
    }
}