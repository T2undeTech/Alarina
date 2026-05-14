package com.alarina.exception;

/**
 * Thrown when a Delivery Code or Return Confirmation Code submitted by a
 * party does not match the value stored against the transaction.
 *
 * <p>Background: when a buyer receives an item via Local Dispatch Mode, the
 * dispatch rider must enter a 6-digit code that only the buyer knows in
 * order for the seller to be paid. A similar mechanism is used for returns.
 * If the entered code is wrong, this exception is thrown.
 *
 * <p>Repeated wrong codes are logged as a security event in Phase 6 — the
 * pattern suggests either a typo (low risk) or an attempt to forge delivery
 * confirmation by someone who does not have the real code (high risk).
 *
 * <p>Mapped to HTTP 400 Bad Request by the global exception handler.
 */
public class InvalidDeliveryCodeException extends RuntimeException {

    public InvalidDeliveryCodeException(String message) {
        super(message);
    }

    public InvalidDeliveryCodeException(String message, Throwable cause) {
        super(message, cause);
    }
}