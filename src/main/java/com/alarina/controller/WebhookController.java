package com.alarina.controller;

import com.alarina.config.PaystackProperties;
import com.alarina.exception.PermanentPaymentException;
import com.alarina.service.EscrowEngineService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Receives Paystack webhook callbacks. This is the SOURCE OF TRUTH for payment
 * confirmation (the buyer's browser redirect/callback is only a backup trigger).
 *
 * <p>SECURITY: /webhooks/** is permitAll and CSRF-exempt in WebSecurityConfig —
 * the webhook is unauthenticated by session/JWT because Paystack can't present a
 * token. The HMAC signature IS the authentication: Paystack signs every delivery
 * with an HMAC-SHA512 of the RAW request body, keyed with our SECRET KEY, sent
 * hex-encoded in the x-paystack-signature header (confirmed against Paystack's
 * current docs — there is NO separate webhook signing secret; the webhookSecret
 * property is Stripe-shaped drift and is set equal to the secret key in config).
 * We verify the signature BEFORE parsing/processing, and compare in constant time.
 *
 * <p>RAW BODY: the body is taken as byte[] (@RequestBody byte[]) so the HMAC is
 * computed over the EXACT bytes Paystack sent. Re-serializing a parsed DTO would
 * change the bytes and break the signature. (Verified nothing upstream drains the
 * request stream.)
 *
 * <p>VERIFY IS TRUTH: this controller never sets a terminal payment state from an
 * event's word. Both charge.success and charge.failed funnel through
 * confirmPayment(reference), which calls Paystack's verify endpoint and settles
 * from the VERIFIED result. This matters because Paystack's hosted checkout lets a
 * buyer retry a declined card under the SAME reference — so charge.failed can be
 * followed by a real charge.success for one reference. Marking FAILED on the
 * charge.failed event alone would wrongly make that terminal and no-op the later
 * success (money taken, no escrow). Routing both through confirmPayment means the
 * verify call decides: still-failed → FAILED; retry-succeeded → funded.
 *
 * <p>RESPONSE RULE (Paystack retries failed deliveries for up to 72h, and
 * confirmPayment is idempotent, so retries are safe free recovery):
 * <ul>
 *   <li>Invalid signature → 401 (reject, do not process).</li>
 *   <li>Valid + processed or duplicate → 200 (stop retrying).</li>
 *   <li>Valid + PERMANENT failure (reference matches no Payment — a retry can
 *       never fix it) → 200 + ERROR log for reconciliation.</li>
 *   <li>Valid + TRANSIENT failure (DB down, lock timeout) → 500, so Paystack
 *       redelivers into the idempotent confirmPayment.</li>
 * </ul>
 *
 * <p>EVENT SCOPE: charge.* → confirmPayment, transfer.* → confirmPayout, and
 * refund.* → confirmRefund (each verify-then-settle); every other event → log and
 * 200 (acknowledged, unprocessed). The refund case matches on transaction_reference
 * (refund events carry no data.reference).
 */
@RestController
@RequestMapping("/webhooks")
public class WebhookController {

    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);

    private static final String SIGNATURE_HEADER = "x-paystack-signature";
    private static final String HMAC_ALGORITHM = "HmacSHA512";

    private final PaystackProperties properties;
    private final EscrowEngineService escrowEngineService;
    private final com.alarina.service.RefundService refundService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public WebhookController(PaystackProperties properties,
                             EscrowEngineService escrowEngineService,
                             com.alarina.service.RefundService refundService) {
        this.properties = properties;
        this.escrowEngineService = escrowEngineService;
        this.refundService = refundService;
    }

    @PostMapping("/paystack")
    public ResponseEntity<String> handlePaystackWebhook(
            @RequestBody(required = false) byte[] rawBody,
            @RequestHeader(value = SIGNATURE_HEADER, required = false) String signature) {

        // 1. Verify the signature BEFORE doing anything else. No body or no
        //    signature header → not a valid Paystack delivery → 401.
        if (rawBody == null || rawBody.length == 0 || signature == null || signature.isBlank()) {
            log.warn("Paystack webhook rejected: missing body or signature header");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Invalid signature");
        }
        if (!signatureMatches(rawBody, signature)) {
            log.warn("Paystack webhook rejected: signature mismatch");
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body("Invalid signature");
        }

        // 2. Signature is valid — now parse the JSON and branch on the event.
        JsonNode root;
        try {
            root = objectMapper.readTree(rawBody);
        } catch (Exception e) {
            // A validly-signed but unparseable body should not be retried (a retry
            // sends the same bytes) — acknowledge with 200 and log.
            log.error("Paystack webhook: valid signature but unparseable body — {}", e.getMessage());
            return ResponseEntity.ok("Acknowledged");
        }

        String event = text(root, "event");
        JsonNode data = root.get("data");
        String reference = (data != null) ? text(data, "reference") : null;

        if (event == null) {
            log.warn("Paystack webhook: valid signature but no event field — acknowledging");
            return ResponseEntity.ok("Acknowledged");
        }

        // 3. Event scope. charge.success and charge.failed both funnel through the
        //    same verify-then-settle path (see VERIFY IS TRUTH in the class doc);
        //    everything else is acknowledged unprocessed.
        switch (event) {
            case "charge.success", "charge.failed" -> {
                if (reference == null) {
                    log.error("Paystack {} with no reference — acknowledging", event);
                    return ResponseEntity.ok("Acknowledged");
                }
                return confirmThroughFunnel(event, reference);
            }
            case "transfer.success", "transfer.failed", "transfer.reversed" -> {
                if (reference == null) {
                    log.error("Paystack {} with no reference — acknowledging", event);
                    return ResponseEntity.ok("Acknowledged");
                }
                return confirmPayoutThroughFunnel(event, reference);
            }
            case "refund.processed", "refund.failed", "refund.pending",
                 "refund.processing", "refund.needs-attention" -> {
                // Refund events do NOT carry data.reference. The match key is
                // data.transaction_reference (the origin charge); data.refund_reference
                // is an audit string (null on the pending event). Read both here,
                // inside the refund branch, leaving the top-level charge/transfer
                // reference extraction untouched.
                if (data == null) {
                    log.error("Paystack {} with no data node — acknowledging", event);
                    return ResponseEntity.ok("Acknowledged");
                }
                String transactionReference = text(data, "transaction_reference");
                String refundReference = text(data, "refund_reference");
                if (transactionReference == null) {
                    log.error("Paystack {} with no transaction_reference — acknowledging", event);
                    return ResponseEntity.ok("Acknowledged");
                }
                return confirmRefundThroughFunnel(event, transactionReference, refundReference);
            }
            default -> {
                // Any other event is acknowledged unprocessed.
                log.info("Paystack webhook: unhandled event '{}' — acknowledging", event);
                return ResponseEntity.ok("Acknowledged");
            }
        }
    }

    /**
     * Both charge.success and charge.failed route here → confirmPayment (the
     * idempotent, verify-first funnel). The 4-way response rule lives here: a
     * PermanentPaymentException (reference matches no Payment) is a 200 + ERROR (a
     * retry can't fix it); any other exception is treated as transient → 500 so
     * Paystack redelivers into the idempotent method.
     */
    private ResponseEntity<String> confirmThroughFunnel(String event, String reference) {
        try {
            escrowEngineService.confirmPayment(reference);
            return ResponseEntity.ok("Processed");
        } catch (PermanentPaymentException e) {
            // Reference we never issued. A retry can never succeed — acknowledge
            // (200) so Paystack stops, and log at ERROR for reconciliation.
            log.error("Paystack {} for unknown reference={} — acknowledging (200) for "
                    + "reconciliation; a retry cannot resolve this", event, reference, e);
            return ResponseEntity.ok("Acknowledged");
        } catch (Exception e) {
            // Transient (DB down, lock timeout, etc.). Return 500 so Paystack
            // redelivers; confirmPayment is idempotent, so the redelivery is safe.
            log.error("Paystack {} for reference={} failed transiently — returning 500 for "
                    + "redelivery: {}", event, reference, e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Retry");
        }
    }

    /**
     * transfer.success / transfer.failed / transfer.reversed route here →
     * confirmPayout (the idempotent, verify-first payout funnel), mirroring
     * confirmThroughFunnel. Same 4-way response rule: a PermanentPaymentException
     * (reference matches no Payout — our ALARINA-PAYOUT-... that we never issued,
     * or a transfer we don't track) is a 200 + ERROR (a retry can't fix it); any
     * other exception is transient → 500 so Paystack redelivers into the
     * idempotent confirmPayout.
     */
    private ResponseEntity<String> confirmPayoutThroughFunnel(String event, String reference) {
        try {
            escrowEngineService.confirmPayout(reference);
            return ResponseEntity.ok("Processed");
        } catch (PermanentPaymentException e) {
            log.error("Paystack {} for unknown payout reference={} — acknowledging (200) for "
                    + "reconciliation; a retry cannot resolve this", event, reference, e);
            return ResponseEntity.ok("Acknowledged");
        } catch (Exception e) {
            log.error("Paystack {} for payout reference={} failed transiently — returning 500 "
                    + "for redelivery: {}", event, reference, e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Retry");
        }
    }

    /**
     * refund.* events route here → confirmRefund (the idempotent, verify-first
     * refund funnel), mirroring confirmPayoutThroughFunnel. Matched by the
     * origin-charge reference (transaction_reference), NOT a refund identifier.
     * Same 4-way response rule: a PermanentPaymentException (no refund row for that
     * origin charge) is a 200 + ERROR (a retry can't fix it); any other exception
     * is transient → 500 so Paystack redelivers into the idempotent confirmRefund.
     */
    private ResponseEntity<String> confirmRefundThroughFunnel(
            String event, String transactionReference, String refundReference) {
        try {
            refundService.confirmRefund(event, transactionReference, refundReference);
            return ResponseEntity.ok("Processed");
        } catch (PermanentPaymentException e) {
            log.error("Paystack {} for unknown refund origin-charge reference={} — acknowledging "
                            + "(200) for reconciliation; a retry cannot resolve this",
                    event, transactionReference, e);
            return ResponseEntity.ok("Acknowledged");
        } catch (Exception e) {
            log.error("Paystack {} for refund origin-charge reference={} failed transiently — "
                            + "returning 500 for redelivery: {}",
                    event, transactionReference, e.getMessage(), e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body("Retry");
        }
    }

    /**
     * Constant-time verify: hex HMAC-SHA512 of the raw body, keyed with the secret
     * key, compared to the header. MessageDigest.isEqual is timing-safe; a plain
     * String.equals would leak timing. The secret key is what Paystack signs with
     * (no separate webhook secret — see the class doc's drift note). The provided
     * signature is lowercased before compare (Paystack sends lowercase hex).
     */
    private boolean signatureMatches(byte[] rawBody, String providedSignatureHex) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(
                    properties.getSecretKey().getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            byte[] computed = mac.doFinal(rawBody);
            String computedHex = toHex(computed);
            // Constant-time comparison over the hex strings' bytes.
            return MessageDigest.isEqual(
                    computedHex.getBytes(StandardCharsets.UTF_8),
                    providedSignatureHex.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            // A crypto failure (bad key, missing algorithm) must NOT pass as valid.
            log.error("Paystack webhook signature computation failed: {}", e.getMessage(), e);
            return false;
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return (v == null || v.isNull()) ? null : v.asText();
    }
}