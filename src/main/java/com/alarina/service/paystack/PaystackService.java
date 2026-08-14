package com.alarina.service.paystack;

import com.alarina.config.PaystackProperties;
import com.alarina.exception.PaymentGatewayException;
import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

/**
 * Adapter for the Paystack payment gateway.
 *
 * <p>All public gateway methods make real HTTP calls to Paystack: funding
 * (initializePayment / verifyPayment, Stage 1), payouts (bank/recipient setup,
 * initiateTransfer / verifyTransfer, Stage 2), and refunds (initiateRefund,
 * Stage 3). The public method signatures are stable contracts downstream
 * services depend on.</p>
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

    // ── Bank list (GET /bank), cached ~24h ──────────────────────────────

    private volatile List<PaystackBank> cachedBanks;
    private volatile Instant banksCachedAt;
    private static final Duration BANKS_TTL = Duration.ofHours(24);

    /**
     * Nigerian banks for the payout-setup dropdown (GET /bank?currency=NGN).
     * Cached in memory with a ~24h TTL - the list is stable and we don't want a
     * Paystack call on every page load. Thread-safe via volatile fields + a
     * whole-list swap (a stale read at worst returns the previous good list).
     * A gateway failure propagates as PaymentGatewayException (through the get
     * helper), so the form surfaces the error rather than a mock list.
     */
    public List<PaystackBank> listBanks() {
        List<PaystackBank> banks = cachedBanks;
        Instant at = banksCachedAt;
        if (banks != null && at != null
                && Duration.between(at, Instant.now()).compareTo(BANKS_TTL) < 0) {
            return banks;
        }
        JsonNode root = get("/bank?currency=NGN&perPage=100");
        JsonNode data = requireData(root, "listBanks");
        List<PaystackBank> fresh = new ArrayList<>();
        for (JsonNode b : data) {
            String name = text(b, "name");
            String code = text(b, "code");
            if (name != null && code != null) {
                fresh.add(new PaystackBank(name, code));
            }
        }
        cachedBanks = fresh;
        banksCachedAt = Instant.now();
        log.info("Paystack listBanks - fetched {} banks", fresh.size());
        return fresh;
    }

    // ── Resolve account (GET /bank/resolve) ─────────────────────────────

    /**
     * Verifies an account number + bank code resolves to a real account and
     * returns the resolved account name (GET /bank/resolve). A non-2xx /
     * status:false (account not found, invalid bank) raises
     * PaymentGatewayException. This is the verify-before-recipient guard: never
     * create a recipient for an account that doesn't resolve, and it is re-called
     * on the confirm step to re-check the (browser-supplied) account+bank.
     */
    public PaystackResolvedAccount resolveAccountNumber(String accountNumber, String bankCode) {
        log.info("Paystack resolveAccountNumber - bankCode={}, acct=****{}",
                bankCode, lastFourSafe(accountNumber));
        JsonNode root = get("/bank/resolve?account_number=" + accountNumber
                + "&bank_code=" + bankCode);
        JsonNode data = requireData(root, "resolveAccountNumber");
        String resolvedNumber = text(data, "account_number");
        String resolvedName = text(data, "account_name");
        if (resolvedName == null) {
            throw new PaymentGatewayException(
                    "Paystack resolve returned no account_name for bank " + bankCode);
        }
        return new PaystackResolvedAccount(
                resolvedNumber != null ? resolvedNumber : accountNumber, resolvedName);
    }

    // ── Create transfer recipient (POST /transferrecipient) ─────────────

    /**
     * Registers a verified bank account as a Paystack transfer recipient and
     * returns the recipient_code payouts transfer to (POST /transferrecipient,
     * type=nuban, currency=NGN). A non-2xx / status:false raises
     * PaymentGatewayException.
     */
    public PaystackRecipient createTransferRecipient(String name, String accountNumber,
                                                     String bankCode) {
        log.info("Paystack createTransferRecipient - name={}, bankCode={}, acct=****{}",
                name, bankCode, lastFourSafe(accountNumber));
        var body = new java.util.HashMap<String, Object>();
        body.put("type", "nuban");
        body.put("name", name);
        body.put("account_number", accountNumber);
        body.put("bank_code", bankCode);
        body.put("currency", "NGN");

        JsonNode root = post("/transferrecipient", body);
        JsonNode data = requireData(root, "createTransferRecipient");
        String recipientCode = text(data, "recipient_code");
        if (recipientCode == null) {
            throw new PaymentGatewayException(
                    "Paystack transferrecipient returned no recipient_code");
        }
        JsonNode details = data.get("details");
        String resolvedName = (details != null && !details.isNull())
                ? text(details, "account_name") : null;
        return new PaystackRecipient(recipientCode,
                resolvedName != null ? resolvedName : name);
    }

    /** Last 4 of an account number for safe logging (never the full PAN). Null-safe. */
    private static String lastFourSafe(String s) {
        if (s == null || s.length() < 4) {
            return "????";
        }
        return s.substring(s.length() - 4);
    }

    /**
     * Initiate a transfer (payout to the seller): POST {baseUrl}/transfer with
     * Authorization: Bearer {secretKey}. Returns Paystack's transfer_code and the
     * (normalized) status; the caller-supplied reference is the idempotency key.
     *
     * <p>THE REFERENCE IS A PARAMETER, NOT MINTED HERE (pin): under record-then-
     * sweep, the sweep generates and PERSISTS the reference on the Payout row
     * BEFORE calling this. So a crash between this POST and the subsequent
     * mark-PENDING is safe - Paystack dedups on the reference, and the retry
     * re-sends the SAME reference and gets the SAME transfer back rather than
     * paying twice. Minting a reference in here would defeat that.
     *
     * <p>Amount is sent as integer kobo. A non-2xx / status:false raises
     * PaymentGatewayException. The status is normalized to a canonical UPPERCASE
     * form; Paystack's `otp` (transfer needs OTP approval) is surfaced visibly as
     * OTP - never coerced to success - so a payout is never treated as sent when
     * it is actually pending an OTP the integration hasn't provided.</p>
     */
    public PaystackTransferResponse initiateTransfer(String recipientCode,
                                                     BigDecimal amount,
                                                     String reason,
                                                     String reference) {
        long amountKobo = toKobo(amount);
        log.info("Paystack initiateTransfer - recipient={}, amount={} NGN ({} kobo), "
                + "reference={}, reason={}", recipientCode, amount, amountKobo, reference, reason);

        var body = new java.util.HashMap<String, Object>();
        body.put("source", "balance");
        body.put("recipient", recipientCode);
        body.put("amount", amountKobo);
        body.put("reason", reason);
        body.put("reference", reference);

        JsonNode root = post("/transfer", body);
        JsonNode data = requireData(root, "initiateTransfer");

        String transferCode = text(data, "transfer_code");
        String canonicalStatus = normalizeTransferStatus(text(data, "status"));
        BigDecimal amountNaira = fromKobo(data.get("amount"));

        return new PaystackTransferResponse(
                transferCode,
                canonicalStatus,
                amountNaira != null ? amountNaira : amount);
    }

    /**
     * Verify a transfer by reference: GET {baseUrl}/transfer/verify/{reference}
     * with Authorization: Bearer {secretKey}. The payout-side mirror of
     * verifyPayment - used by the transfer webhook (after transfer.success /
     * transfer.failed) as the SOURCE OF TRUTH, so a payout's terminal state is set
     * from Paystack's verified status, never the webhook event's word alone.
     *
     * <p>The status is normalized to canonical UPPERCASE (success -> SUCCESSFUL,
     * failed -> FAILED, reversed -> REVERSED, etc.). The amount is converted from
     * Paystack's integer kobo back to Naira. A non-2xx / status:false raises
     * PaymentGatewayException (carrying any Paystack code) through the get helper.
     */
    public PaystackTransferResponse verifyTransfer(String reference) {
        log.info("Paystack verifyTransfer - reference={}", reference);

        JsonNode root = get("/transfer/verify/" + reference);
        JsonNode data = requireData(root, "verifyTransfer");

        String transferCode = text(data, "transfer_code");
        String canonicalStatus = normalizeTransferStatus(text(data, "status"));
        BigDecimal amountNaira = fromKobo(data.get("amount"));

        return new PaystackTransferResponse(transferCode, canonicalStatus, amountNaira);
    }

    /**
     * Initiate a refund to the original payer: POST {baseUrl}/refund with
     * Authorization: Bearer {secretKey}. The buyer's money goes back to the
     * ORIGINAL payment method (Paystack routes it to the card/account the charge
     * came from) - so there is no destination account to supply, unlike a
     * transfer. Returns Paystack's own numeric refund id and the normalized status.
     *
     * <p>THE `transaction` FIELD IS THE ORIGINAL CHARGE'S REFERENCE (pin): the
     * caller passes the transaction's SUCCESSFUL funding Payment's gatewayReference
     * here. Paystack looks the charge up by it and reverses to source.
     *
     * <p>NO CLIENT-SUPPLIED IDEMPOTENCY KEY (unlike initiateTransfer): the refund
     * API takes only the CHARGE reference; Paystack MINTS the refund's own id and
     * returns it (and separately emits a refund_reference on the webhook, a
     * DIFFERENT value). So there is no reference we can re-send to dedup a retry -
     * the crash-window is handled by the caller's claim-before-POST (INITIATING)
     * state plus stale-claim reconciliation against Paystack's List Refunds, NOT
     * by a dedup key here.
     *
     * <p>Amount is sent as integer kobo (toKobo inside, mirroring initiateTransfer -
     * the boundary contract is BigDecimal Naira in, kobo only inside). A non-2xx /
     * status:false raises PaymentGatewayException (carrying any Paystack code)
     * through the post helper. The status is normalized to a canonical UPPERCASE
     * form; every Paystack refund state is surfaced visibly (needs-attention ->
     * NEEDS_ATTENTION, never folded into a success/processing bucket).
     */
    public PaystackRefundResponse initiateRefund(String transactionReference,
                                                 BigDecimal amount,
                                                 String reason) {
        long amountKobo = toKobo(amount);
        log.info("Paystack initiateRefund - transaction={}, amount={} NGN ({} kobo), reason={}",
                transactionReference, amount, amountKobo, reason);

        var body = new java.util.HashMap<String, Object>();
        body.put("transaction", transactionReference);
        body.put("amount", amountKobo);
        if (reason != null && !reason.isBlank()) {
            body.put("reason", reason);
        }

        JsonNode root = post("/refund", body);
        JsonNode data = requireData(root, "initiateRefund");

        // Paystack's Create Refund response identifies the refund by a NUMERIC
        // id (there is NO refund_reference field in this response - that string
        // only appears later on the refund webhook, and it is a DIFFERENT value
        // from this id). We read the id here for our own audit/correlation (it is
        // also the key List Refunds returns). The refund WEBHOOK is matched by the
        // origin-charge reference, not by any refund identifier, so a null id here
        // is not fatal - the row still advances and the webhook settles it.
        String paystackRefundId = text(data, "id");
        String canonicalStatus = normalizeRefundStatus(text(data, "status"));
        BigDecimal amountNaira = fromKobo(data.get("amount"));

        return new PaystackRefundResponse(
                paystackRefundId,
                canonicalStatus,
                amountNaira != null ? amountNaira : amount);
    }

    /**
     * List refunds Paystack holds for an origin-charge (GET /refund?transaction=
     * {reference}). Used ONLY by the stale-claim reconciler: when a refund row was
     * claimed (INITIATING) and the process crashed before storing the Paystack id,
     * this tells us whether the POST actually reached Paystack. Returns one entry
     * per refund on that transaction with its Paystack id, normalized status, and
     * Naira amount, so the reconciler can amount-check before adopting. Empty list
     * when Paystack has no refund for the charge (safe to re-initiate). A non-2xx /
     * status:false raises PaymentGatewayException through the get helper.
     */
    public List<PaystackRefundSummary> listRefundsForTransaction(String chargeReference) {
        log.info("Paystack listRefundsForTransaction - transaction={}", chargeReference);
        JsonNode root = get("/refund?transaction=" + chargeReference);
        JsonNode data = requireData(root, "listRefundsForTransaction");
        List<PaystackRefundSummary> out = new ArrayList<>();
        if (data.isArray()) {
            for (JsonNode r : data) {
                String id = text(r, "id");
                String status = normalizeRefundStatus(text(r, "status"));
                BigDecimal amountNaira = fromKobo(r.get("amount"));
                out.add(new PaystackRefundSummary(id, status, amountNaira));
            }
        }
        return out;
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
            // Carry Paystack's error code (when present) so callers can classify
            // permanent vs transient failures on the code, not the HTTP status.
            String[] ge = extractGatewayError(e);
            throw new PaymentGatewayException(
                    "Paystack POST " + path + " failed: " + e.getMessage(), ge[0], e);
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
            String[] ge = extractGatewayError(e);
            throw new PaymentGatewayException(
                    "Paystack GET " + path + " failed: " + e.getMessage(), ge[0], e);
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

    /**
     * Pulls Paystack's machine-readable `code` (and message) out of a non-2xx
     * response body. RestClient throws RestClientResponseException on 4xx/5xx;
     * its response body is Paystack's {status:false, message, code, type}. We
     * parse it so the thrown PaymentGatewayException can carry the code, letting
     * the payout sweep classify permanent (e.g. transfer_unavailable) vs
     * transient failures. Best-effort: returns null code if the body is absent
     * or unparseable (a transport error has no HTTP body at all).
     */
    private String[] extractGatewayError(Exception e) {
        if (e instanceof org.springframework.web.client.RestClientResponseException rcre) {
            try {
                String body = rcre.getResponseBodyAsString();
                if (body != null && !body.isBlank()) {
                    JsonNode err = new com.fasterxml.jackson.databind.ObjectMapper().readTree(body);
                    String code = err.hasNonNull("code") ? err.get("code").asText() : null;
                    String message = err.hasNonNull("message") ? err.get("message").asText() : null;
                    return new String[]{code, message};
                }
            } catch (Exception ignore) {
                // Unparseable body - fall through to null code.
            }
        }
        return new String[]{null, null};
    }

    private JsonNode requireData(JsonNode root, String op) {
        JsonNode data = root.get("data");
        if (data == null || data.isNull()) {
            throw new PaymentGatewayException("Paystack " + op + " returned no data node");
        }
        return data;
    }

    // ── Value helpers ────────────────────────────────────────────────────

    /**
     * Naira → integer kobo. longValueExact() throws on any sub-kobo fraction
     * (correct - money is exact). Kobo is Paystack's wire unit ONLY: it is minted
     * here at the send boundary and NEVER leaves this class - every public method
     * accepts and returns Naira BigDecimal.
     */
    private long toKobo(BigDecimal naira) {
        if (naira == null) {
            throw new PaymentGatewayException("Amount must not be null");
        }
        return naira.multiply(BigDecimal.valueOf(100)).longValueExact();
    }

    /**
     * Paystack integer kobo → Naira. movePointLeft(2) keeps it in BigDecimal (no
     * double). Kobo is Paystack's wire unit ONLY: it is converted back to Naira
     * here at the read boundary and NEVER leaves this class as kobo.
     */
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

    /**
     * Map Paystack's raw TRANSFER status to a canonical UPPERCASE form. Paystack
     * transfer statuses include success / failed / pending / otp / abandoned /
     * reversed. Critically, `otp` (the transfer is held pending an OTP approval)
     * is surfaced as OTP - NEVER coerced to success - so the payout path can tell
     * "sent" from "waiting on an OTP we haven't supplied". Anything unrecognized
     * is uppercased as-is so it's visible rather than silently mapped.
     */
    private String normalizeTransferStatus(String raw) {
        if (raw == null) {
            return "UNKNOWN";
        }
        return switch (raw.trim().toLowerCase()) {
            case "success" -> "SUCCESSFUL";
            case "failed" -> "FAILED";
            case "pending" -> "PENDING";
            case "otp" -> "OTP";
            case "abandoned" -> "ABANDONED";
            case "reversed" -> "REVERSED";
            default -> raw.trim().toUpperCase();
        };
    }

    /**
     * Map Paystack's raw REFUND status to a canonical UPPERCASE form. Paystack
     * refund statuses: pending / processing / processed / failed / needs-attention.
     * House style - surface, never coerce: `processed` is the success terminal
     * (-> COMPLETED); `needs-attention` (Paystack accepted the refund but needs
     * the customer's bank details to continue) is surfaced as NEEDS_ATTENTION,
     * NEVER folded into PROCESSING, so a stuck refund is visible and recoverable
     * via Paystack's retry-refund flow. pending/processing collapse to the single
     * in-flight PROCESSING. null -> UNKNOWN; anything unrecognized is uppercased
     * as-is (visible, not silently bucketed). The refund WEBHOOK is the source of
     * truth for the terminal state - this normalization just keeps the adapter's
     * output canonical.
     */
    private String normalizeRefundStatus(String raw) {
        if (raw == null) {
            return "UNKNOWN";
        }
        return switch (raw.trim().toLowerCase()) {
            case "processed" -> "COMPLETED";
            case "failed" -> "FAILED";
            case "needs-attention" -> "NEEDS_ATTENTION";
            case "pending", "processing" -> "PROCESSING";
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