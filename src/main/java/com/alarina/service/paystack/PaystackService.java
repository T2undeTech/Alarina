package com.alarina.service.paystack;

import com.alarina.config.PaystackProperties;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Adapter for the Paystack payment gateway.
 *
 * <p>Current state: STUB. All four methods return mock data with [STUB]
 * log entries. Real HTTP calls to api.paystack.co are wired in Phase 7,
 * replacing only the bodies of these methods — the public signatures are
 * stable contracts that downstream services depend on.</p>
 */
@Service
public class PaystackService {

    private static final Logger log = LoggerFactory.getLogger(PaystackService.class);

    private final PaystackProperties properties;

    public PaystackService(PaystackProperties properties) {
        this.properties = properties;
    }

    /**
     * Initialize a payment. In production: POST {baseUrl}/transaction/initialize
     * with Authorization: Bearer {secretKey}. Returns an authorization URL the
     * buyer's browser is redirected to.
     */
    public PaystackInitializeResponse initializePayment(PaystackInitializeRequest request) {
        log.info("[STUB] Paystack initializePayment - amount={}, email={}, reference={}",
                request.amount(), request.email(), request.reference());
        // TODO Phase 7: real HTTP POST to {baseUrl}/transaction/initialize
        String mockAuthUrl = "https://checkout.paystack.com/mock/" + UUID.randomUUID();
        String mockAccessCode = "ACCESS_" + UUID.randomUUID();
        return new PaystackInitializeResponse(
                mockAuthUrl,
                mockAccessCode,
                request.reference()
        );
    }

    /**
     * Verify a payment by reference. In production: GET
     * {baseUrl}/transaction/verify/{reference} with Authorization: Bearer
     * {secretKey}. Used by both the webhook handler (after charge.success)
     * and as a fallback poll.
     */
    public PaystackVerifyResponse verifyPayment(String reference) {
        log.info("[STUB] Paystack verifyPayment - reference={}", reference);
        // TODO Phase 7: real HTTP GET to {baseUrl}/transaction/verify/{reference}
        return new PaystackVerifyResponse(
                "SUCCESSFUL",
                reference,
                BigDecimal.ZERO,
                Instant.now(),
                "card"
        );
    }

    /**
     * Initiate a transfer (payout to seller). In production: two-step flow —
     * first POST /transferrecipient to register the seller's bank account,
     * then POST /transfer to actually move funds.
     */
    public PaystackTransferResponse initiateTransfer(String recipientCode,
                                                     BigDecimal amount,
                                                     String reason) {
        log.info("[STUB] Paystack initiateTransfer - recipient={}, amount={}, reason={}",
                recipientCode, amount, reason);
        // TODO Phase 7: real HTTP POST to {baseUrl}/transfer
        return new PaystackTransferResponse(
                "TRF_" + UUID.randomUUID(),
                "PENDING",
                amount
        );
    }

    /**
     * Initiate a refund to the original payer. In production: POST
     * {baseUrl}/refund with the original transaction reference.
     */
    public PaystackRefundResponse initiateRefund(String transactionReference,
                                                 BigDecimal amount,
                                                 String reason) {
        log.info("[STUB] Paystack initiateRefund - transaction={}, amount={}, reason={}",
                transactionReference, amount, reason);
        // TODO Phase 7: real HTTP POST to {baseUrl}/refund
        return new PaystackRefundResponse(
                "REF_" + UUID.randomUUID(),
                "PENDING",
                amount
        );
    }
}