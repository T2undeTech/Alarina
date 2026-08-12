package com.alarina.service.paystack;

import com.alarina.config.PaystackProperties;
import com.alarina.exception.PaymentGatewayException;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * Adapter for the Paystack payment gateway.
 *
 * <p>initializePayment and verifyPayment make real HTTP calls to Paystack
 * (Phase 7 Stage 1). initiateTransfer and initiateRefund are still STUBS —
 * wired in Stages 2 and 3. The public method signatures are stable contracts
 * downstream services depend on; only bodies change between stages.</p>
 *
 * <p>BOUNDARY RULE: this adapter is the ONLY place that sees Paystack's raw
 * wire strings. Paystack's charge status ("success"/"failed"/"abandoned",
 * lowercase) is normalized here to a single canonical UPPERCASE form
 * ("SUCCESSFUL"/"FAILED"/"ABANDONED") before it leaves the adapter, so no
 * downstream comparison is coupled to Paystack's spelling. Amounts cross this
 * boundary in Naira (BigDecimal); the kobo integer form Paystack uses exists
 * only inside these methods.</p>
 */
@Service
public class PaystackService {

    private static final Logger log = LoggerFactory.getLogger(PaystackService.class);

    private final PaystackProperties properties;
    private final RestClient restClient;

    public PaystackService(PaystackProperties properties) {
        this.properties = properties;
        // Bounded connect/read timeouts so a hung Paystack call surfaces as a
        // PaymentGatewayException (through the helpers' catch) rather than pinning
        // a request thread indefinitely. 5s to connect, 30s to read a response.
        var factory = new org.springframework.http.client.SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(java.time.Duration.ofSeconds(5));
        factory.setReadTimeout(java.time.Duration.ofSeconds(30));
        // One RestClient bound to Paystack's base URL. The Bearer secret key is
        // set per-request (not baked into a default header) so it always reflects
        // the current property value. spring-boot-starter-web provides RestClient
        // and Jackson; no extra dependency.
        this.restClient = RestClient.builder()
                .baseUrl(properties.getBaseUrl())
                .requestFactory(factory)
                .build();
    }

    /**
     * Initialize a payment: POST {baseUrl}/transaction/initialize with
     * Authorization: Bearer {secretKey}. Returns the authorization (checkout)
     * URL the buyer's browser is redirected to.
     *
     * <p>Amount is sent as integer kobo. Paystack's envelope is
     * {@code {status, message, data:{authorization_url, access_code, reference}}};
     * a non-2xx response or {@code status:false} raises PaymentGatewayException
     * rather than returning a mock-shaped value.</p>
     */
    public PaystackInitializeResponse initializePayment(PaystackInitializeRequest request) {
        long amountKobo = toKobo(request.amount());
        log.info("Paystack initializePayment - amount={} NGN ({} kobo), email={}, reference={}",
                request.amount(), amountKobo, request.email(), request.reference());

        // Body keys are Paystack's snake_case wire names. callback_url tells
        // Paystack where to redirect the browser after checkout (cosmetic - the
        // webhook does the real work); its value is built by the caller.
        var body = new java.util.HashMap<String, Object>();
        body.put("email", request.email());
        body.put("amount", amountKobo);
        body.put("reference", request.reference());
        if (request.callbackUrl() != null && !request.callbackUrl().isBlank()) {
            body.put("callback_url", request.callbackUrl());
        }

        JsonNode root = post("/transaction/initialize", body);
        JsonNode data = requireData(root, "initialize");

        String authorizationUrl = text(data, "authorization_url");
        String accessCode = text(data, "access_code");
        String reference = text(data, "reference");
        if (authorizationUrl == null || reference == null) {
            throw new PaymentGatewayException(
                    "Paystack initialize returned no authorization_url/reference for reference "
                            + request.reference());
        }
        return new PaystackInitializeResponse(authorizationUrl, accessCode, reference);
    }

    /**
     * Verify a payment by reference: GET {baseUrl}/transaction/verify/{reference}
     * with Authorization: Bearer {secretKey}. Used by the webhook handler (after
     * charge.success) and by the callback page as a fallback poll — both funnel
     * through the app's idempotent confirmPayment.
     *
     * <p>The returned status is normalized to canonical UPPERCASE. The amount is
     * converted from Paystack's integer kobo back to Naira (movePointLeft(2)).
     * paid_at is parsed ISO-8601 → Instant (null-safe: an unpaid/abandoned charge
     * has no paid_at).</p>
     */
    public PaystackVerifyResponse verifyPayment(String reference) {
        log.info("Paystack verifyPayment - reference={}", reference);

        JsonNode root = get("/transaction/verify/" + reference);
        JsonNode data = requireData(root, "verify");

        String canonicalStatus = normalizeStatus(text(data, "status"));
        String returnedReference = text(data, "reference");
        BigDecimal amountNaira = fromKobo(data.get("amount"));
        Instant paidAt = parseInstant(text(data, "paid_at"));
        String channel = text(data, "channel");

        return new PaystackVerifyResponse(
                canonicalStatus,
                returnedReference != null ? returnedReference : reference,
                amountNaira,
                paidAt,
                channel);
    }

    /**
     * Initiate a transfer (payout to seller). STUB - wired in Stage 2. In
     * production: POST /transferrecipient then POST /transfer.
     */
    public PaystackTransferResponse initiateTransfer(String recipientCode,
                                                     BigDecimal amount,
                                                     String reason) {
        log.info("[STUB] Paystack initiateTransfer - recipient={}, amount={}, reason={}",
                recipientCode, amount, reason);
        // TODO Phase 7 Stage 2: real HTTP POST to {baseUrl}/transfer
        return new PaystackTransferResponse(
                "TRF_" + UUID.randomUUID(),
                "PENDING",
                amount
        );
    }

    /**
     * Initiate a refund to the original payer. STUB - wired in Stage 3. In
     * production: POST {baseUrl}/refund with the original transaction reference.
     */
    public PaystackRefundResponse initiateRefund(String transactionReference,
                                                 BigDecimal amount,
                                                 String reason) {
        log.info("[STUB] Paystack initiateRefund - transaction={}, amount={}, reason={}",
                transactionReference, amount, reason);
        // TODO Phase 7 Stage 3: real HTTP POST to {baseUrl}/refund
        return new PaystackRefundResponse(
                "REF_" + UUID.randomUUID(),
                "PENDING",
                amount
        );
    }

    // ── HTTP helpers ─────────────────────────────────────────────────────

    /** POST a JSON body, return the parsed envelope, or raise on transport/gateway failure. */
    private JsonNode post(String path, Object body) {
        try {
            JsonNode root = restClient.post()
                    .uri(path)
                    .header("Authorization", "Bearer " + properties.getSecretKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
            return requireOk(root, path);
        } catch (PaymentGatewayException e) {
            throw e;
        } catch (Exception e) {
            // RestClient throws on non-2xx (RestClientResponseException) and on
            // transport errors (including the bounded timeouts above) - all are
            // gateway failures the caller must see, never a silent mock return.
            throw new PaymentGatewayException(
                    "Paystack POST " + path + " failed: " + e.getMessage(), e);
        }
    }

    /** GET a path, return the parsed envelope, or raise on transport/gateway failure. */
    private JsonNode get(String path) {
        try {
            JsonNode root = restClient.get()
                    .uri(path)
                    .header("Authorization", "Bearer " + properties.getSecretKey())
                    .retrieve()
                    .body(JsonNode.class);
            return requireOk(root, path);
        } catch (PaymentGatewayException e) {
            throw e;
        } catch (Exception e) {
            throw new PaymentGatewayException(
                    "Paystack GET " + path + " failed: " + e.getMessage(), e);
        }
    }

    /** Paystack wraps every response in {status:boolean, message, data}. status:false is a failure. */
    private JsonNode requireOk(JsonNode root, String path) {
        if (root == null) {
            throw new PaymentGatewayException("Paystack " + path + " returned an empty body");
        }
        JsonNode status = root.get("status");
        if (status == null || !status.asBoolean(false)) {
            String message = root.hasNonNull("message") ? root.get("message").asText() : "unknown error";
            throw new PaymentGatewayException("Paystack " + path + " returned status=false: " + message);
        }
        return root;
    }

    private JsonNode requireData(JsonNode root, String op) {
        JsonNode data = root.get("data");
        if (data == null || data.isNull()) {
            throw new PaymentGatewayException("Paystack " + op + " returned no data node");
        }
        return data;
    }

    // ── Value helpers ────────────────────────────────────────────────────

    /** Naira → integer kobo. longValueExact() throws on any sub-kobo fraction (correct - money is exact). */
    private long toKobo(BigDecimal naira) {
        if (naira == null) {
            throw new PaymentGatewayException("Amount must not be null");
        }
        return naira.multiply(BigDecimal.valueOf(100)).longValueExact();
    }

    /** Paystack integer kobo → Naira. movePointLeft(2) keeps it in BigDecimal (no double). */
    private BigDecimal fromKobo(JsonNode amountNode) {
        if (amountNode == null || amountNode.isNull()) {
            return BigDecimal.ZERO;
        }
        return BigDecimal.valueOf(amountNode.asLong()).movePointLeft(2);
    }

    /**
     * Map Paystack's raw charge status to the canonical UPPERCASE form used
     * everywhere else. Paystack sends lowercase ("success"/"failed"/
     * "abandoned"); anything unrecognized is surfaced as-is uppercased so an
     * unexpected value is visible rather than silently coerced to success.
     */
    private String normalizeStatus(String raw) {
        if (raw == null) {
            return "UNKNOWN";
        }
        return switch (raw.trim().toLowerCase()) {
            case "success" -> "SUCCESSFUL";
            case "failed" -> "FAILED";
            case "abandoned" -> "ABANDONED";
            default -> raw.trim().toUpperCase();
        };
    }

    private Instant parseInstant(String iso) {
        if (iso == null || iso.isBlank()) {
            return null;
        }
        try {
            // Paystack paid_at is ISO-8601 (e.g. 2026-08-12T10:15:30.000Z).
            return Instant.parse(iso);
        } catch (DateTimeParseException e) {
            // Some Paystack timestamps carry an offset without a 'Z' - fall back
            // to OffsetDateTime parsing before giving up.
            try {
                return java.time.OffsetDateTime.parse(iso).toInstant();
            } catch (DateTimeParseException e2) {
                log.warn("Could not parse Paystack paid_at '{}' - leaving null", iso);
                return null;
            }
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return (v == null || v.isNull()) ? null : v.asText();
    }
}