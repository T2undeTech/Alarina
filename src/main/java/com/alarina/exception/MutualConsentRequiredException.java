package com.alarina.exception;

/**
 * Thrown when an action requires both parties (buyer and seller) to have
 * given explicit consent, but at least one party has not.
 *
 * <p>Primary use case in Alarina: Local Dispatch Mode. A dispatch rider or
 * bus driver cannot be assigned until both the buyer and the seller have
 * each independently accepted the local-dispatch terms. If the seller tries
 * to assign a rider before the buyer has agreed, this exception is thrown.
 *
 * <p>Mapped to HTTP 412 Precondition Failed by the global exception handler.
 */
public class MutualConsentRequiredException extends RuntimeException {

    public MutualConsentRequiredException(String message) {
        super(message);
    }

    public MutualConsentRequiredException(String message, Throwable cause) {
        super(message, cause);
    }
}