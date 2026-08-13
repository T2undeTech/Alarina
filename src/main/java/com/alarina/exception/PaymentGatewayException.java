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
 *
 * <p>Optionally carries {@code gatewayCode}: Paystack returns a machine-readable
 * {@code code} on many error bodies (e.g. {@code "transfer_unavailable"}). When
 * present it lets callers classify PERMANENT vs TRANSIENT failures on the code
 * rather than guessing from the HTTP status — the payout sweep uses this to mark
 * a payout FAILED on a non-retryable rejection instead of retrying forever. Null
 * when the failure had no code (a transport error/timeout, or an error body
 * without one).
 */
public class PaymentGatewayException extends RuntimeException {

    private final String gatewayCode;

    public PaymentGatewayException(String message) {
        super(message);
        this.gatewayCode = null;
    }

    public PaymentGatewayException(String message, Throwable cause) {
        super(message, cause);
        this.gatewayCode = null;
    }

    public PaymentGatewayException(String message, String gatewayCode) {
        super(message);
        this.gatewayCode = gatewayCode;
    }

    public PaymentGatewayException(String message, String gatewayCode, Throwable cause) {
        super(message, cause);
        this.gatewayCode = gatewayCode;
    }

    /** Paystack's machine-readable error code, or null if none was present. */
    public String getGatewayCode() {
        return gatewayCode;
    }
}