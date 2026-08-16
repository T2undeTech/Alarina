package com.alarina.service;

import com.alarina.exception.PaymentGatewayException;
import com.alarina.exception.PermanentPaymentException;
import com.alarina.model.entity.Payment;
import com.alarina.model.entity.Refund;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.PaymentStatus;
import com.alarina.model.enums.RefundStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.PaymentRepository;
import com.alarina.repository.RefundRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.paystack.PaystackRefundResponse;
import com.alarina.service.paystack.PaystackRefundSummary;
import com.alarina.service.paystack.PaystackService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owns the money-movement side of a buyer refund: RECORD (at each decision
 * site), SWEEP (initiate the real Paystack refund out of band), and RECONCILE
 * (recover claims stranded by a crash). The refund analogue of the payout
 * pipeline in EscrowEngineService.
 *
 * <p>DECISION vs MONEY (pin 2). The DECISION to refund is made and finalised at
 * the trigger site - a dispute resolution, a cancellation acceptance, a
 * completed return - which flips the transaction and escrow to REFUNDED there.
 * Those sites call {@link #recordRefundFor} to record a Refund row (the MONEY
 * truth), then this service moves the money and the webhook confirms it. A
 * FAILED refund never un-does the decision - it means the buyer is still owed,
 * so admins are notified and it is requeueable.
 *
 * <p>ORIGIN-CHARGE ALLOWLIST (pin 3 / legacy [cannot-do-honestly]). A refund is
 * issued against the transaction's SUCCESSFUL funding Payment's gatewayReference.
 * Only a reference our REAL funding path minted - prefixed {@value #REAL_REFERENCE_PREFIX}
 * - is sent to Paystack. Anything else (a SIM-... simulated-era reference, or the
 * LEGACY-NO-CHARGE-TX sentinel used when there is no funding payment at all) is
 * recorded NEEDS_MANUAL and NEVER POSTed. This is a POSITIVE allowlist, not a
 * blocklist: an unrecognized future reference format fails safe to manual review
 * rather than being sent to Paystack blind, and a SIM-... reference names no real
 * charge so POSTing it would error.
 *
 * <p>CRASH WINDOW (pin 1). Paystack refunds have NO client-supplied idempotency
 * key (unlike transfers), so the sweep cannot rely on Paystack de-duping a retry.
 * Instead the sweep CLAIMS a row (PENDING -> INITIATING) in its own small
 * transaction BEFORE the POST; the sweep selects only PENDING, so a claimed row
 * is never double-POSTed on the normal path. A row stranded in INITIATING by a
 * crash (POST reached Paystack but the id was never stored) is recovered by
 * {@link #runRefundReconciler()} - it checks List Refunds for the charge and,
 * amount-checked, either adopts the existing refund or reverts to PENDING.
 *
 * <p>PARTIAL_REFUND is NOT wired here (deferred - admin-manual v1). It is a split
 * settlement (a refund leg to the buyer AND a payout leg to the seller from one
 * resolution); the payout leg is Registered-Business-gated regardless. Wiring it
 * later must also migrate the one-automated-refund-per-transaction key on
 * Refund.gatewayReference (its unique constraint currently enforces that rule).
 */
@Service
public class RefundService {

    private static final Logger log = LoggerFactory.getLogger(RefundService.class);

    /** The reference prefix our real Paystack funding path mints (Stage 1). */
    private static final String REAL_REFERENCE_PREFIX = "ALARINA-";

    /** Sentinel prefix stored on gatewayReference when no funding payment exists. */
    private static final String LEGACY_SENTINEL_PREFIX = "LEGACY-NO-CHARGE-TX-";

    /**
     * How long a row may sit in INITIATING before the reconciler treats it as a
     * stranded claim. Comfortably longer than a normal claim->POST->store cycle
     * (sub-second) so the reconciler only ever picks up genuine crashes, not
     * in-flight claims.
     */
    private static final long STALE_CLAIM_MINUTES = 10;

    private final RefundRepository refundRepository;
    private final PaymentRepository paymentRepository;
    private final UserRepository userRepository;
    private final PaystackService paystackService;
    private final NotificationService notificationService;
    private final RefundService self;

    public RefundService(RefundRepository refundRepository,
                         PaymentRepository paymentRepository,
                         UserRepository userRepository,
                         PaystackService paystackService,
                         NotificationService notificationService,
                         @Lazy RefundService self) {
        this.refundRepository = refundRepository;
        this.paymentRepository = paymentRepository;
        this.userRepository = userRepository;
        this.paystackService = paystackService;
        this.notificationService = notificationService;
        this.self = self;
    }

    // ── RECORD (called from each refund-owed decision site) ─────────────

    /**
     * Records the platform's intent to refund the buyer a specific amount for a
     * transaction. Called from a decision site (dispute/cancellation/return) that
     * has ALREADY flipped tx/escrow to REFUNDED - this only records the money
     * truth. The amount is passed in by the caller (computed once from the
     * resolving policy) and SNAPSHOTTED on the row here; it is never recomputed
     * downstream (pin 3).
     *
     * <p>Looks up the transaction's SUCCESSFUL funding Payment and applies the
     * origin-charge allowlist: an {@value #REAL_REFERENCE_PREFIX} reference is
     * recorded PENDING (the sweep will POST it); anything else (SIM-... or the
     * LEGACY-NO-CHARGE-TX sentinel) is recorded NEEDS_MANUAL and admins are
     * notified to settle it out of band. The origin reference (or the sentinel) is
     * stored on gatewayReference, so the column uniformly means "the origin-charge
     * reference this refund is (or would be) issued against."
     *
     * <p>The unique constraint on gatewayReference structurally prevents a second
     * automated refund on the same charge: a duplicate insert throws, surfacing a
     * double-record bug rather than silently issuing two refunds. Legacy
     * transactions with no funding payment store a per-transaction sentinel
     * (LEGACY-NO-CHARGE-TX-{id}) here rather than null - the column is NOT NULL,
     * and the sentinel is still unique per transaction, so the same one-refund
     * guarantee holds for them too.
     *
     * <p>Runs in the CALLER's transaction (no new boundary): the decision and the
     * money-intent record commit together, so there is never a REFUNDED escrow
     * without a Refund row, nor the reverse.
     */
    @Transactional(rollbackFor = Exception.class)
    public Refund recordRefundFor(Transaction tx, BigDecimal amount, String reason) {
        // Purpose-scoped: the refund's origin charge is the FUNDING payment ONLY,
        // never the seller's SELLER_PLATFORM_FEE charge. Without the purpose filter, a
        // transaction with a paid platform fee has two SUCCESSFUL payments, and the
        // fee's ALARINA-SELLERFEE- reference passes the ALARINA- allowlist below —
        // so a full buyer refund could be POSTed against the small fee charge. The
        // filter confines the origin lookup to the funding charge.
        Optional<Payment> paymentOpt = paymentRepository
                .findFirstByTransactionIdAndPurposeAndStatusOrderByIdAsc(
                        tx.getId(), com.alarina.model.enums.PaymentPurpose.FUNDING,
                        PaymentStatus.SUCCESSFUL);

        // The origin-charge reference this refund is issued against. When no
        // SUCCESSFUL funding payment exists (a legacy/simulated-era transaction),
        // store a NAMED SENTINEL rather than null - gatewayReference is NOT NULL,
        // and the sentinel is unique per transaction so the one-automated-refund-
        // per-transaction constraint still holds. The sentinel does not start with
        // the real-funding prefix, so the allowlist below correctly lands it
        // NEEDS_MANUAL.
        String originReference = paymentOpt
                .map(Payment::getGatewayReference)
                .orElse(LEGACY_SENTINEL_PREFIX + tx.getId());

        boolean refundable = originReference.startsWith(REAL_REFERENCE_PREFIX);

        Refund refund = new Refund();
        refund.setTransaction(tx);
        refund.setGatewayReference(originReference);   // real ALARINA-... ref, SIM-... ref, or the sentinel
        refund.setAmount(amount);
        refund.setReason(reason);
        refund.setStatus(refundable ? RefundStatus.PENDING : RefundStatus.NEEDS_MANUAL);
        Refund saved = refundRepository.save(refund);

        if (refundable) {
            log.info("Refund recorded PENDING: refundId={}, txId={}, amount={}, originRef={}",
                    saved.getId(), tx.getId(), amount, originReference);
        } else {
            log.warn("Refund recorded NEEDS_MANUAL (no real Paystack charge to refund against): "
                            + "refundId={}, txId={}, amount={}, originRef={}",
                    saved.getId(), tx.getId(), amount, originReference);
            notifyAdminsManualRefund(tx, saved, originReference);
        }
        return saved;
    }

    // ── SWEEP (scheduled: initiate real refunds out of band) ────────────

    /**
     * Picks up PENDING refunds and initiates each with Paystack OUTSIDE any DB
     * transaction, via the @Lazy self proxy so each gets its own boundary
     * (mirrors the payout sweep and the return monitors). Selects only PENDING,
     * so a row already claimed (INITIATING) or terminal is never re-initiated.
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 105000)
    public void runRefundSweep() {
        List<Long> pendingIds = refundRepository.findByStatus(RefundStatus.PENDING)
                .stream()
                .map(Refund::getId)
                .toList();

        log.info("Refund sweep: {} PENDING refund(s) to initiate", pendingIds.size());

        for (Long refundId : pendingIds) {
            try {
                self.initiatePendingRefund(refundId);
            } catch (Exception e) {
                log.error("Failed to initiate refund {}: {}", refundId, e.getMessage(), e);
            }
        }
    }

    /**
     * Initiates a single PENDING refund, in the crash-safe claim->POST->store
     * sequence. Public so it runs via the @Lazy self proxy (its own transaction
     * boundaries around the HTTP call). NOT itself @Transactional - it composes
     * three separately-committed steps around one un-transactional POST:
     * <ol>
     *   <li>CLAIM (own tx): PENDING -> INITIATING, committed BEFORE the POST. A
     *       crash after this leaves the row INITIATING (never re-POSTed by the
     *       PENDING-only sweep) for the reconciler to recover.</li>
     *   <li>POST (no tx): the real Paystack refund call.</li>
     *   <li>STORE (own tx): on success, record the Paystack refund id + move to
     *       PROCESSING (the webhook settles the terminal state). On a definitive
     *       gateway failure, to FAILED + notify admins (money still owed).</li>
     * </ol>
     */
    public void initiatePendingRefund(Long refundId) {
        // 1. CLAIM - own transaction, commits before the POST.
        RefundClaim claim = self.claimForInitiation(refundId);
        if (claim == null) {
            return;   // not PENDING anymore (raced another run) - skip
        }

        // 2. POST - no transaction around the network call.
        PaystackRefundResponse response;
        try {
            response = paystackService.initiateRefund(
                    claim.chargeReference(), claim.amount(), claim.reason());
        } catch (PaymentGatewayException e) {
            // Definitive gateway failure (non-2xx / status:false). Move to FAILED
            // and notify admins - money still owed, never quiet.
            self.markRefundFailed(refundId, e.getMessage());
            return;
        }

        // 3. STORE - own transaction.
        self.applyRefundInitiation(refundId, response);
    }

    /**
     * Claim step (own tx): flip PENDING -> INITIATING and return the data the POST
     * needs. Returns null if the row is no longer PENDING (another sweep run
     * claimed it, or it was reconciled), so the caller skips. The updatedAt bump
     * on this save is the staleness clock the reconciler reads.
     */
    @Transactional(rollbackFor = Exception.class)
    public RefundClaim claimForInitiation(Long refundId) {
        Refund refund = refundRepository.findById(refundId).orElse(null);
        if (refund == null || refund.getStatus() != RefundStatus.PENDING) {
            return null;
        }
        refund.setStatus(RefundStatus.INITIATING);
        refundRepository.save(refund);
        return new RefundClaim(
                refund.getGatewayReference(), refund.getAmount(), refund.getReason());
    }

    /**
     * Store step (own tx) after a successful POST: record Paystack's refund id and
     * move INITIATING -> PROCESSING (or a terminal if Paystack already reported one,
     * though normally the webhook drives the terminal state). Guarded to INITIATING
     * so a reconciler that already adopted this row (moving it to PROCESSING) is not
     * overwritten.
     */
    @Transactional(rollbackFor = Exception.class)
    public void applyRefundInitiation(Long refundId, PaystackRefundResponse response) {
        Refund refund = refundRepository.findById(refundId).orElseThrow();
        if (refund.getStatus() != RefundStatus.INITIATING) {
            // Reconciler (or a webhook) already advanced it - leave it be.
            log.info("Refund {} no longer INITIATING at store step (status={}) - skipping",
                    refundId, refund.getStatus());
            return;
        }
        refund.setPaystackRefundId(response.paystackRefundId());
        RefundStatus mapped = mapInitiationStatus(response.status());
        refund.setStatus(mapped);
        if (mapped == RefundStatus.COMPLETED) {
            refund.setCompletedAt(Instant.now());
        }
        refundRepository.save(refund);
        log.info("Refund initiated: refundId={}, paystackRefundId={}, status={}",
                refundId, response.paystackRefundId(), mapped);
    }

    /**
     * Maps the POST's immediate status to our enum for the store step. Normally
     * Paystack returns pending/processing here and the WEBHOOK drives the terminal
     * COMPLETED/FAILED - so anything not already terminal lands at PROCESSING.
     * needs-attention is surfaced as NEEDS_ATTENTION (Paystack accepted it but
     * needs the customer's bank details), never hidden.
     */
    private RefundStatus mapInitiationStatus(String canonicalStatus) {
        return switch (canonicalStatus) {
            case "COMPLETED" -> RefundStatus.COMPLETED;
            case "FAILED" -> RefundStatus.FAILED;
            case "NEEDS_ATTENTION" -> RefundStatus.NEEDS_ATTENTION;
            default -> RefundStatus.PROCESSING;   // pending/processing/unknown -> in-flight
        };
    }

    /**
     * Failure step (own tx): a definitive gateway rejection at initiate. Move the
     * row to FAILED (money still owed - requeueable) and notify admins. Guarded to
     * INITIATING so it doesn't stomp a row the reconciler moved.
     */
    @Transactional(rollbackFor = Exception.class)
    public void markRefundFailed(Long refundId, String detail) {
        Refund refund = refundRepository.findById(refundId).orElseThrow();
        if (refund.getStatus() != RefundStatus.INITIATING) {
            return;
        }
        refund.setStatus(RefundStatus.FAILED);
        refundRepository.save(refund);
        log.error("Refund FAILED at initiate: refundId={}, txId={} - buyer still owed, "
                        + "requeueable. Detail: {}",
                refundId, refund.getTransaction().getId(), detail);
        notifyAdminsRefundFailed(refund.getTransaction(), refund, detail);
    }

    // ── RECONCILE (recover claims stranded by a crash) ──────────────────

    /**
     * Recovers refunds stranded in INITIATING by a crash between the POST and the
     * store step. For each stale claim (INITIATING older than
     * {@value #STALE_CLAIM_MINUTES} minutes), asks Paystack List Refunds whether a
     * refund actually exists for the charge, AMOUNT-CHECKED:
     * <ul>
     *   <li>a refund found whose amount == our snapshotted amount -> ADOPT it
     *       (store its Paystack id, move to PROCESSING; the webhook finishes it);</li>
     *   <li>a refund found but the amount DIFFERS -> move to NEEDS_MANUAL and notify
     *       admins ONCE. An amount-divergent refund at Paystack is a human's problem;
     *       NEEDS_MANUAL is a TERMINAL so the row exits this selection and cannot
     *       re-notify every cycle, and is NOT FAILED (requeueing could double-refund);</li>
     *   <li>no refund found -> the POST never reached Paystack: revert to PENDING
     *       for the sweep to re-initiate.</li>
     * </ul>
     * Each reconciliation runs in its own transaction via the self proxy. Runs on
     * a lazy cadence (staleness is 10 min, so a slow sweep is fine).
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 135000)
    public void runRefundReconciler() {
        Instant cutoff = Instant.now().minus(STALE_CLAIM_MINUTES, ChronoUnit.MINUTES);
        List<Long> staleIds = refundRepository
                .findByStatusAndUpdatedAtBefore(RefundStatus.INITIATING, cutoff)
                .stream()
                .map(Refund::getId)
                .toList();

        log.info("Refund reconciler: {} stale INITIATING claim(s) to reconcile", staleIds.size());

        for (Long refundId : staleIds) {
            try {
                self.reconcileStaleClaim(refundId);
            } catch (Exception e) {
                log.error("Failed to reconcile stale refund claim {}: {}",
                        refundId, e.getMessage(), e);
            }
        }
    }

    /**
     * Reconciles a single stale INITIATING claim (own tx). Re-checks the state and
     * staleness inside the transaction (the sweep is un-transactional and could
     * have raced), then does the amount-checked List Refunds adoption described on
     * {@link #runRefundReconciler()}. The List Refunds call is a network call held
     * inside this transaction - acceptable here (rare recovery path, one row at a
     * time), unlike the high-volume sweep which keeps its POST out of any tx.
     */
    @Transactional(rollbackFor = Exception.class)
    public void reconcileStaleClaim(Long refundId) {
        Refund refund = refundRepository.findById(refundId).orElse(null);
        if (refund == null || refund.getStatus() != RefundStatus.INITIATING) {
            return;   // advanced since the sweep - nothing to do
        }
        Instant cutoff = Instant.now().minus(STALE_CLAIM_MINUTES, ChronoUnit.MINUTES);
        if (refund.getUpdatedAt() != null && refund.getUpdatedAt().isAfter(cutoff)) {
            return;   // re-claimed/touched since the sweep - no longer stale
        }

        String chargeReference = refund.getGatewayReference();
        List<PaystackRefundSummary> existing =
                paystackService.listRefundsForTransaction(chargeReference);

        // Find a refund at Paystack whose amount matches our snapshot.
        Optional<PaystackRefundSummary> match = existing.stream()
                .filter(r -> r.amount() != null
                        && r.amount().compareTo(refund.getAmount()) == 0)
                .findFirst();

        if (match.isPresent()) {
            // ADOPT - the POST did reach Paystack; the crash was only before store.
            PaystackRefundSummary adopted = match.get();
            refund.setPaystackRefundId(adopted.paystackRefundId());
            refund.setStatus(RefundStatus.PROCESSING);   // webhook will finish it
            refundRepository.save(refund);
            log.info("Reconciler ADOPTED existing Paystack refund: refundId={}, txId={}, "
                            + "paystackRefundId={}, amount={}",
                    refundId, refund.getTransaction().getId(),
                    adopted.paystackRefundId(), refund.getAmount());
            return;
        }

        // No amount-matching refund. Two sub-cases: a refund exists but the amount
        // DIFFERS (terminal - never adopt, never requeue), or none exists (safe to
        // re-initiate).
        boolean anyRefundExists = !existing.isEmpty();
        if (anyRefundExists) {
            // Amount-divergent refund at Paystack - a human's problem. Do NOT adopt
            // and do NOT silently re-POST (that could double-refund). Move to the
            // NEEDS_MANUAL TERMINAL so the row EXITS the reconciler's selection -
            // leaving it INITIATING would re-select, re-list, and re-notify every
            // interval forever. NOT FAILED: FAILED is requeueable, and requeueing an
            // amount-mismatched row could issue a second, divergent refund. Notify
            // admins ONCE (this branch runs once, at the terminal transition).
            refund.setStatus(RefundStatus.NEEDS_MANUAL);
            refund.setReason(refund.getReason()
                    + " | Amount-mismatched refund found at Paystack during reconciliation - "
                    + "see admin notification.");
            refundRepository.save(refund);
            log.error("Reconciler found a Paystack refund for txId={} (refundId={}) whose amount "
                            + "does NOT match the snapshot {} - moved to NEEDS_MANUAL, escalating "
                            + "to admins.",
                    refund.getTransaction().getId(), refundId, refund.getAmount());
            notifyAdminsRefundAmountMismatch(refund.getTransaction(), refund, existing);
            return;
        }

        // None found - the POST never reached Paystack. Revert to PENDING so the
        // sweep re-initiates cleanly.
        refund.setStatus(RefundStatus.PENDING);
        refundRepository.save(refund);
        log.info("Reconciler reverted stranded claim to PENDING (no Paystack refund found): "
                        + "refundId={}, txId={}",
                refundId, refund.getTransaction().getId());
    }

    // ── CONFIRM (settle from the refund webhook) ────────────────────────

    /**
     * Settles a refund from a Paystack refund webhook (refund.processed /
     * refund.failed / refund.pending / refund.processing / refund.needs-attention).
     * The refund analogue of confirmPayout, and matched the same way the whole
     * Stage-3 design is matched: by the ORIGIN-CHARGE reference. The webhook's
     * transaction_reference is the charge reference; we look the Refund up by it
     * (row-locked), because the refund API/webhook expose no single shared refund
     * identifier (the numeric API id and the webhook's refund_reference are
     * different values, and the pending event carries the latter as null). The
     * unique gatewayReference makes this lookup unambiguous while one automated
     * refund per transaction holds (PARTIAL_REFUND deferred).
     *
     * <p>SETTLEABLE-STATE GATE - admit EVERY state Paystack can still legitimately
     * move from (the payout reversal-after-success lesson): PROCESSING and
     * INITIATING are the normal in-flight states, and NEEDS_ATTENTION MUST be
     * settleable too - its lifecycle is NEEDS_ATTENTION -> an admin supplies the
     * customer's bank details via Paystack's retry-refund -> Paystack emits
     * refund.processed. A gate that admitted only PROCESSING/INITIATING would
     * no-op that completion and strand the refund forever in our books after it
     * actually completed at Paystack. Terminal states (COMPLETED/FAILED/
     * NEEDS_MANUAL) no-op at INFO; PENDING no-ops at WARN (a refund webhook for a
     * row we have not POSTed is an anomaly worth seeing).
     *
     * <p>VERIFY IS TRUTH: we never settle from the event's word. We call List
     * Refunds for the charge and locate the refund by AMOUNT MATCH against our
     * snapshotted amount (the SAME discipline reconcileStaleClaim uses), then
     * settle from that verified refund's status. If refunds exist for the charge
     * but none match our amount, we do NOT settle - same as the reconciler's
     * mismatch branch: NEEDS_MANUAL + a reason note + one admin notify. If List
     * Refunds is EMPTY for a row we believe is in-flight, we log ERROR and change
     * nothing (a redelivery or the reconciler retries) rather than guess.
     *
     * <p>Row-locked (PESSIMISTIC_WRITE) so duplicate/retried webhooks serialise and
     * settle once. An unknown origin reference raises PermanentPaymentException
     * (funnel -> 200 + reconcile). The webhook's refund_reference, when present, is
     * stored on the audit column regardless of outcome.
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmRefund(String event, String originChargeReference,
                              String webhookRefundReference) {
        Refund refund = refundRepository
                .findByGatewayReferenceForUpdate(originChargeReference)
                .orElseThrow(() -> new PermanentPaymentException(
                        "No refund for origin-charge reference: " + originChargeReference));

        // Store the webhook's refund_reference for audit whenever it is present
        // (the pending event carries it null; a later event fills it in).
        if (webhookRefundReference != null && !webhookRefundReference.isBlank()) {
            refund.setWebhookRefundReference(webhookRefundReference);
        }

        RefundStatus current = refund.getStatus();

        // Settleable-state gate (see javadoc). NEEDS_ATTENTION included so a
        // retry-refund completion (refund.processed) is not dropped.
        boolean settleable = current == RefundStatus.PROCESSING
                || current == RefundStatus.INITIATING
                || current == RefundStatus.NEEDS_ATTENTION;
        if (!settleable) {
            if (current == RefundStatus.PENDING) {
                log.warn("confirmRefund: {} for refundId={} (txId={}) but row is PENDING "
                                + "(not yet POSTed) - anomaly; leaving as-is, saving audit ref only.",
                        event, refund.getId(), refund.getTransaction().getId());
            } else {
                log.info("confirmRefund no-op: {} for refundId={} - already terminal ({}).",
                        event, refund.getId(), current);
            }
            refundRepository.save(refund);   // persist the audit ref if it was set
            return;
        }

        // VERIFY IS TRUTH: locate the refund at Paystack by amount match.
        List<PaystackRefundSummary> existing =
                paystackService.listRefundsForTransaction(originChargeReference);

        if (existing.isEmpty()) {
            // Paystack shows no refund for a row we believe is in-flight. Do not
            // guess - log and leave unchanged; a redelivery or the reconciler will
            // retry once Paystack catches up.
            log.error("confirmRefund: {} for refundId={} (txId={}) but List Refunds is EMPTY "
                            + "for charge {} - no state change; awaiting redelivery/reconciliation.",
                    event, refund.getId(), refund.getTransaction().getId(), originChargeReference);
            refundRepository.save(refund);   // audit ref only
            return;
        }

        Optional<PaystackRefundSummary> match = existing.stream()
                .filter(r -> r.amount() != null
                        && r.amount().compareTo(refund.getAmount()) == 0)
                .findFirst();

        if (match.isEmpty()) {
            // Refunds exist for the charge but none match our snapshot amount -
            // same treatment as the reconciler's mismatch branch: do NOT settle,
            // move to NEEDS_MANUAL (terminal, exits any retry), note it, notify once.
            refund.setStatus(RefundStatus.NEEDS_MANUAL);
            refund.setReason(refund.getReason()
                    + " | Refund webhook (" + event + ") but no amount-matching refund at "
                    + "Paystack for this charge - see admin notification.");
            refundRepository.save(refund);
            log.error("confirmRefund: {} for refundId={} (txId={}) - Paystack has refund(s) for "
                            + "charge {} but none match snapshot {} - moved to NEEDS_MANUAL, "
                            + "escalating.",
                    event, refund.getId(), refund.getTransaction().getId(),
                    originChargeReference, refund.getAmount());
            notifyAdminsRefundAmountMismatch(refund.getTransaction(), refund, existing);
            return;
        }

        PaystackRefundSummary verified = match.get();

        // Adopt Paystack's numeric refund id if we do not already hold it (a
        // webhook can beat the sweep's store step, which is where it is normally
        // recorded).
        if (refund.getPaystackRefundId() == null
                && verified.paystackRefundId() != null) {
            refund.setPaystackRefundId(verified.paystackRefundId());
        }

        // Settle from the VERIFIED status, not the event name.
        settleFromVerifiedStatus(refund, event, verified.status());
    }

    /**
     * Applies the verified Paystack refund status to the row and fires the right
     * notification. COMPLETED -> completedAt + BUYER notified (money is on its way
     * back to their original payment method). FAILED -> reason + ADMINS notified
     * (money still owed, requeueable). NEEDS_ATTENTION -> ADMINS notified (Paystack
     * needs the customer's bank details, and we do NOT hold buyer bank details -
     * refunds go to the original card - so it is genuinely stuck for a human).
     * PROCESSING (from pending/processing) -> ensure PROCESSING, no notification.
     */
    private void settleFromVerifiedStatus(Refund refund, String event, String verifiedStatus) {
        Transaction tx = refund.getTransaction();
        switch (verifiedStatus) {
            case "COMPLETED" -> {
                refund.setStatus(RefundStatus.COMPLETED);
                refund.setCompletedAt(Instant.now());
                refundRepository.save(refund);
                log.info("Refund COMPLETED (webhook {} + verified): refundId={}, txId={}, amount={}",
                        event, refund.getId(), tx.getId(), refund.getAmount());
                notificationService.createInAppAndEmailNotification(tx.getBuyer(),
                        "Refund sent",
                        "Your refund of NGN " + refund.getAmount() + " for Transaction ID: "
                                + tx.getId() + " has been sent back to your original payment "
                                + "method. Card refunds can take a few business days to appear.");
            }
            case "FAILED" -> {
                refund.setStatus(RefundStatus.FAILED);
                refundRepository.save(refund);
                log.error("Refund FAILED (webhook {} + verified): refundId={}, txId={} - buyer "
                                + "still owed, requeueable.",
                        event, refund.getId(), tx.getId());
                notifyAdminsRefundFailed(tx, refund,
                        "Paystack reported the refund failed (verified).");
            }
            case "NEEDS_ATTENTION" -> {
                refund.setStatus(RefundStatus.NEEDS_ATTENTION);
                refundRepository.save(refund);
                log.warn("Refund NEEDS_ATTENTION (webhook {} + verified): refundId={}, txId={} - "
                                + "Paystack needs the customer's bank details; stuck for a human.",
                        event, refund.getId(), tx.getId());
                notifyAdminsRefundNeedsAttention(tx, refund);
            }
            case "PROCESSING" -> {
                if (refund.getStatus() != RefundStatus.PROCESSING) {
                    refund.setStatus(RefundStatus.PROCESSING);
                }
                refundRepository.save(refund);
                log.info("Refund PROCESSING (webhook {} + verified): refundId={}, txId={}",
                        event, refund.getId(), tx.getId());
            }
            default -> {
                // Unknown verified status - surface, do not guess. Persist any audit
                // ref already set; leave the lifecycle state alone.
                refundRepository.save(refund);
                log.error("confirmRefund: refundId={} verified status '{}' unrecognized "
                                + "(webhook {}) - no state change.",
                        refund.getId(), verifiedStatus, event);
            }
        }
    }

    // ── Admin notifications ─────────────────────────────────────────────

    private void notifyAdminsManualRefund(Transaction tx, Refund refund, String originReference) {
        String refDesc = originReference.startsWith(LEGACY_SENTINEL_PREFIX)
                ? "no real funding charge on record"
                : "a non-Paystack reference (" + originReference + ")";
        for (User admin : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(admin,
                    "Refund needs manual handling",
                    "A refund of NGN " + refund.getAmount() + " is owed on Transaction ID: "
                            + tx.getId() + " but it has " + refDesc + ", so it cannot be sent "
                            + "through Paystack automatically. Settle it out of band and record "
                            + "it. (Refund ID: " + refund.getId() + ")");
        }
    }

    private void notifyAdminsRefundFailed(Transaction tx, Refund refund, String detail) {
        for (User admin : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(admin,
                    "Refund failed - action needed",
                    "The refund of NGN " + refund.getAmount() + " for Transaction ID: "
                            + tx.getId() + " could not be sent: " + detail
                            + " The buyer is still owed this money - once the cause is resolved, "
                            + "the refund can be retried. (Refund ID: " + refund.getId() + ")");
        }
    }

    private void notifyAdminsRefundAmountMismatch(Transaction tx, Refund refund,
                                                  List<PaystackRefundSummary> existing) {
        StringBuilder found = new StringBuilder();
        for (PaystackRefundSummary r : existing) {
            if (found.length() > 0) found.append("; ");
            found.append("id ").append(r.paystackRefundId())
                    .append(" amount NGN ").append(r.amount())
                    .append(" (").append(r.status()).append(")");
        }
        for (User admin : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(admin,
                    "Refund amount mismatch - manual review",
                    "A refund was being initiated for Transaction ID: " + tx.getId()
                            + " for NGN " + refund.getAmount() + ", but Paystack already holds a "
                            + "refund for this charge with a different amount [" + found + "]. It "
                            + "has NOT been adopted automatically and is marked for manual review. "
                            + "Reconcile it by hand. (Refund ID: " + refund.getId() + ")");
        }
    }

    private void notifyAdminsRefundNeedsAttention(Transaction tx, Refund refund) {
        for (User admin : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(admin,
                    "Refund needs attention - bank details required",
                    "The refund of NGN " + refund.getAmount() + " for Transaction ID: "
                            + tx.getId() + " is stuck at Paystack: it could not be sent to the "
                            + "customer's original payment method and Paystack needs the customer's "
                            + "bank account details to continue. Resolve it through Paystack's "
                            + "retry-refund flow. (Refund ID: " + refund.getId() + ")");
        }
    }

    // ── Small carriers ──────────────────────────────────────────────────

    /** Data the POST needs, read out of the row inside the claim transaction. */
    public record RefundClaim(String chargeReference, BigDecimal amount, String reason) {}
}