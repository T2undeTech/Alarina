package com.alarina.exception;

/**
 * Thrown when a service method is called against a transaction, return,
 * or other workflow entity that is in the wrong FSM (finite-state machine)
 * state for that operation.
 *
 * <p>Examples in the Alarina escrow lifecycle:
 * <ul>
 *   <li>Buyer tries to confirm receipt on a transaction that was never paid.</li>
 *   <li>Seller tries to dispatch an order that was already cancelled.</li>
 *   <li>Admin tries to escalate a dispute that has already been resolved.</li>
 * </ul>
 *
 * <p>Mapped to HTTP 409 Conflict by the global exception handler in Phase 6.
 */
public class InvalidStateException extends RuntimeException {

    public InvalidStateException(String message) {
        super(message);
    }

    public InvalidStateException(String message, Throwable cause) {
        super(message, cause);
    }
}