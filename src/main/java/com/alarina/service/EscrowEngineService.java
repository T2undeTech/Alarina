package com.alarina.service;

import com.alarina.config.EscrowConstants;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.PermanentPaymentException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Payment;
import com.alarina.model.entity.Payout;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.FeePayer;
import com.alarina.model.enums.PaymentStatus;
import com.alarina.model.enums.PayoutStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.PaymentRepository;
import com.alarina.repository.PayoutRepository;
import com.alarina.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import com.alarina.service.paystack.PaystackInitializeRequest;
import com.alarina.service.paystack.PaystackInitializeResponse;
import com.alarina.service.paystack.PaystackService;
import com.alarina.service.paystack.PaystackTransferResponse;
import com.alarina.service.paystack.PaystackVerifyResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alarina.controller.dto.DispatchRequest;
import com.alarina.model.entity.DeliveryConfirmation;
import com.alarina.model.enums.DeliveryMode;

/**
 * The escrow state machine. Owns the post-acceptance transaction
 * lifecycle: ACCEPTED → PAID → DISPATCHED → DELIVERED → COMPLETED, plus
 * the scheduled monitor that auto-completes transactions whose buyer
 * inspection window has expired.
 *
 * <p>Designed so each completion runs in its own database transaction
 * even when triggered by the monitor: the monitor finds candidate IDs
 * in a read step and then completes each one through a self-injected
 * proxy, so one failure can't cascade-fail the rest.
 */
@Service
public class EscrowEngineService {

    private static final Logger log = LoggerFactory.getLogger(EscrowEngineService.class);

    /** Clock zone for deadline boundaries — Nigeria observes no DST. */
    private static final ZoneId WAT = ZoneId.of("Africa/Lagos");

    private final TransactionRepository transactionRepository;
    private final EscrowRecordRepository escrowRecordRepository;
    private final PaymentRepository paymentRepository;
    private final PayoutRepository payoutRepository;
    private final com.alarina.repository.UserRepository userRepository;
    private final TransactionFeeService transactionFeeService;
    private final NotificationService notificationService;
    private final ManualDeliveryService manualDeliveryService;
    private final FeeAgreementService feeAgreementService;
    private final DisputeService disputeService;
    private final CancellationService cancellationService;
    private final PaystackService paystackService;
    private final RefundService refundService;
    private final com.alarina.repository.ReturnRequestRepository returnRequestRepository;

    /** Browser-facing base URL for building Paystack's callback_url (ngrok in dev). */
    @org.springframework.beans.factory.annotation.Value("${alarina.public-base-url}")
    private String publicBaseUrl;


    /**
     * Self-injection (via @Lazy to avoid circular construction) lets the
     * scheduled monitor invoke completeTransaction through Spring's
     * proxy, giving each completion its own @Transactional boundary.
     */
    private final EscrowEngineService self;

    public EscrowEngineService(TransactionRepository transactionRepository,
                               EscrowRecordRepository escrowRecordRepository,
                               PaymentRepository paymentRepository,
                               PayoutRepository payoutRepository,
                               com.alarina.repository.UserRepository userRepository,
                               TransactionFeeService transactionFeeService,
                               NotificationService notificationService,
                               ManualDeliveryService manualDeliveryService,
                               FeeAgreementService feeAgreementService,
                               DisputeService disputeService,
                               CancellationService cancellationService,
                               PaystackService paystackService,
                               RefundService refundService,
                               com.alarina.repository.ReturnRequestRepository returnRequestRepository,
                               @Lazy EscrowEngineService self) {
        this.transactionRepository = transactionRepository;
        this.escrowRecordRepository = escrowRecordRepository;
        this.paymentRepository = paymentRepository;
        this.payoutRepository = payoutRepository;
        this.userRepository = userRepository;
        this.transactionFeeService = transactionFeeService;
        this.notificationService = notificationService;
        this.manualDeliveryService = manualDeliveryService;
        this.feeAgreementService = feeAgreementService;
        this.disputeService = disputeService;
        this.cancellationService = cancellationService;
        this.paystackService = paystackService;
        this.refundService = refundService;
        this.returnRequestRepository = returnRequestRepository;
        this.self = self;
    }

    // ── Buyer initiates real payment: creates PENDING Payment, returns checkout URL ──

    /**
     * Starts a real Paystack payment for an ACCEPTED transaction and returns the
     * hosted-checkout URL the controller redirects the buyer to. Replaces the old
     * synchronous fundEscrow: nothing is funded here - the transaction stays
     * ACCEPTED and a PENDING Payment is created; escrow/PAID happen later in
     * confirmPayment when the webhook/callback confirms the charge.
     *
     * <p>THE CHARGED AMOUNT (pin: one amount, three places): the buyer total is
     * agreedAmount + buyerFee - the EXACT computation fundEscrow used. That same
     * figure is stored on the Payment AND sent to Paystack (as kobo, inside the
     * adapter). confirmPayment's amount check compares Paystack's verified amount
     * against payment.getAmount(), so it is only correct if this equality holds:
     * the amount recorded here must be the amount sent to Paystack here.
     *
     * <p>NO DB TRANSACTION ACROSS THE HTTP CALL (pin): this method is deliberately
     * NOT @Transactional. It does plain-read gates, then (if replacing a stale
     * PENDING) one small transactional abandon, then the Paystack initialize with
     * NO transaction open, then one small transactional save of the new Payment.
     * A failure after initialize is safe: the buyer never received the URL, and
     * Paystack's unused initialize simply expires.
     *
     * <p>REUSE vs ABANDON-AND-REPLACE (pin: Paystack references are single-use):
     * a repeat Fund click with an existing PENDING Payment that HAS a stored
     * checkout URL redirects to that same URL (no new row, no new initialize). A
     * PENDING Payment WITHOUT a stored URL (a prior initiate that failed to save,
     * or a legacy row) cannot be re-initialized under its single-use reference, so
     * it is marked ABANDONED and a fresh Payment with a new reference is created.
     */
    public String initiatePayment(Long txId, User buyer) {
        // Plain read + gates (no transaction open) - the same gates fundEscrow
        // enforced: transaction exists, this buyer owns it, it is ACCEPTED, and
        // (LOCAL_DISPATCH) the buyer has consented.
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));
        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException("Only the buyer can fund the escrow");
        }
        if (tx.getStatus() != TransactionStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "Transaction can only be funded from ACCEPTED state. Current: "
                            + tx.getStatus());
        }
        if (tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH
                && !tx.isBuyerDispatchConsented()) {
            throw new InvalidStateException(
                    "You must consent to Local Dispatch before funding this transaction.");
        }

        // Reuse: an existing PENDING payment WITH a stored checkout URL - redirect
        // to the same Paystack checkout rather than creating another.
        for (Payment existing : paymentRepository.findByTransaction(tx)) {
            if (existing.getStatus() == PaymentStatus.PENDING
                    && existing.getAuthorizationUrl() != null
                    && !existing.getAuthorizationUrl().isBlank()) {
                log.info("initiatePayment reuse: txId={} reusing PENDING payment {} checkout URL",
                        txId, existing.getId());
                return existing.getAuthorizationUrl();
            }
        }

        // No reusable PENDING payment. Abandon any stale PENDING rows (single-use
        // reference can't be re-initialized) in their own transaction, before the
        // HTTP call.
        self.abandonStalePendingPayments(tx.getId());

        // Compute the buyer total ONCE (pin: one amount) - agreedAmount + buyerFee,
        // exactly as fundEscrow computed the charge.
        BigDecimal buyerFee = transactionFeeService.calculateBuyerFee(tx.getAgreedAmount());
        BigDecimal buyerTotal = tx.getAgreedAmount().add(buyerFee);

        // A fresh, unique, human-readable reference. The gatewayReference unique
        // constraint enforces uniqueness; the short UUID suffix avoids collision.
        String reference = "ALARINA-" + txId + "-"
                + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        // The browser returns here after checkout (cosmetic - the webhook does the
        // real funding). Built from the configured public base URL, never hardcoded.
        String callbackUrl = publicBaseUrl + "/payments/" + txId + "/callback";

        // Paystack initialize - NO transaction open across this HTTP call (pin).
        // A gateway failure throws PaymentGatewayException, which the controller
        // surfaces; no Payment row exists yet, so nothing to roll back.
        PaystackInitializeResponse init = paystackService.initializePayment(
                new PaystackInitializeRequest(buyerTotal, buyer.getEmail(), reference, callbackUrl));

        // Persist the PENDING Payment (reference + amount + stored checkout URL) in
        // its own transaction, after the HTTP call succeeded. confirmPayment will
        // later find this by reference and complete it.
        self.createPendingPayment(tx.getId(), init.reference(), buyerTotal,
                init.authorizationUrl());

        log.info("initiatePayment: txId={} reference={} amount={} - PENDING payment created, "
                + "redirecting to checkout", txId, init.reference(), buyerTotal);

        return init.authorizationUrl();
    }

    /**
     * Marks any PENDING payments on a transaction ABANDONED, in its own boundary.
     * Called before creating a replacement (a single-use Paystack reference can't
     * be re-initialized, so an un-redirectable PENDING row is abandoned, not reused).
     * Own transaction so the HTTP call in initiatePayment stays outside any tx.
     */
    @Transactional(rollbackFor = Exception.class)
    public void abandonStalePendingPayments(Long txId) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));
        for (Payment p : paymentRepository.findByTransaction(tx)) {
            if (p.getStatus() == PaymentStatus.PENDING) {
                p.setStatus(PaymentStatus.ABANDONED);
                p.setAuthorizationUrl(null);
                paymentRepository.save(p);
                log.info("Abandoned stale PENDING payment {} on txId={}", p.getId(), txId);
            }
        }
    }

    /**
     * Creates and saves a PENDING Payment for a transaction, in its own boundary.
     * Called after a successful Paystack initialize, so the HTTP call stays
     * outside any transaction (pin). The stored authorizationUrl lets a repeat
     * Fund click reuse the same checkout.
     */
    @Transactional(rollbackFor = Exception.class)
    public void createPendingPayment(Long txId, String reference, BigDecimal amount,
                                     String authorizationUrl) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));
        Payment payment = new Payment();
        payment.setTransaction(tx);
        payment.setGatewayReference(reference);
        payment.setAmount(amount);
        payment.setStatus(PaymentStatus.PENDING);
        payment.setPurpose(com.alarina.model.enums.PaymentPurpose.FUNDING);
        payment.setAuthorizationUrl(authorizationUrl);
        paymentRepository.save(payment);
    }

    // ── Paystack-confirmed funding: ACCEPTED → PAID (webhook/callback funnel) ──

    /**
     * Confirms a Paystack-verified payment and funds the escrow, keyed by the
     * gateway reference. This is the SHARED, IDEMPOTENT funnel that BOTH the
     * webhook (source of truth) and the callback page (backup trigger) call —
     * whichever arrives first wins; the second is a no-op. It replaces the old
     * synchronous fundEscrow flip: the transaction stays ACCEPTED from
     * initiate until a real charge is confirmed here, then flips to PAID.
     *
     * <p>The Payment row is created PENDING at initiate (the initiate endpoint);
     * this method finds it by reference (UNDER A PESSIMISTIC ROW LOCK — see
     * below) and completes it. Flow:
     * <ol>
     *   <li>Find + LOCK the Payment by reference. No match →
     *       PermanentPaymentException: a retry can never fix a reference we never
     *       issued (the webhook maps this to 200 + an ERROR log).</li>
     *   <li>Idempotency: already SUCCESSFUL → no-op return (duplicate delivery).
     *       FAILED/ABANDONED → no-op return (a settled negative outcome is not
     *       re-opened by a late duplicate).</li>
     *   <li>Verify with Paystack (source of truth). Not SUCCESSFUL → do not flip;
     *       charge failed/abandoned marks the Payment accordingly, anything else
     *       leaves it PENDING for a later confirmation or reconciliation.</li>
     *   <li>Amount check: the verified amount must equal the Payment's amount
     *       (the buyer total charged). Mismatch → loud log, stay PENDING, no
     *       flip — never fund on a wrong-amount charge.</li>
     *   <li>On verified success + amount match: Payment SUCCESSFUL, EscrowRecord
     *       HELD, transaction ACCEPTED → PAID, notify the seller — exactly the
     *       funding fundEscrow did, now gated on a real confirmed charge.</li>
     * </ol>
     *
     * <p>CONCURRENCY: the webhook and the callback fire near-simultaneously by
     * design (Paystack sends both at once). A plain check-then-act on the PENDING
     * status would let BOTH pass the gate and BOTH create an EscrowRecord (double
     * escrow). So the lookup takes a PESSIMISTIC_WRITE row lock: the first caller
     * holds the Payment row for its transaction; the second blocks, and when the
     * first commits (Payment now SUCCESSFUL) the second re-reads, sees non-PENDING,
     * and no-ops. This row lock is what makes the shared funnel safe under the
     * deliberate double-delivery.
     *
     * <p>Idempotent + row-locked so Paystack's retries are safe (a duplicate is a
     * no-op), which is what lets the webhook return 500 on a transient failure and
     * rely on redelivery.
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmPayment(String reference) {
        // PESSIMISTIC_WRITE lookup (not the plain findByGatewayReference): serializes
        // the webhook/callback race at the row so only one caller funds.
        Payment payment = paymentRepository.findByGatewayReferenceForUpdate(reference)
                .orElseThrow(() -> new PermanentPaymentException(
                        "No payment found for gateway reference: " + reference));

        // Idempotency gate (count-from-committed-state): only a PENDING payment is
        // actionable. An already-terminal payment (SUCCESSFUL from a prior
        // delivery, or FAILED/ABANDONED) is left untouched — a duplicate webhook
        // or a callback racing the webhook must be a no-op, not a re-process. The
        // second caller in the race re-reads here (post first-committer) and returns.
        if (payment.getStatus() != PaymentStatus.PENDING) {
            log.info("confirmPayment no-op: reference={} already {}",
                    reference, payment.getStatus());
            return;
        }

        // Route by charge purpose BEFORE any funding logic. A SELLER_PLATFORM_FEE charge
        // (the seller's pre-dispatch platform fee) must NOT create escrow or run
        // the funding path — it has its own confirm handler. A null purpose is a
        // legacy funding charge (predates the column), so it falls through to
        // funding, which is correct. Only an explicit SELLER_PLATFORM_FEE diverts.
        if (payment.getPurpose() == com.alarina.model.enums.PaymentPurpose.SELLER_PLATFORM_FEE) {
            confirmSellerPlatformFeePayment(reference);
            return;
        }

        Transaction tx = payment.getTransaction();

        // Source of truth: verify the charge directly with Paystack. The adapter
        // returns a canonical status and the amount already converted to Naira.
        PaystackVerifyResponse verify = paystackService.verifyPayment(reference);

        // Not a success: record a settled negative outcome, or leave PENDING.
        // valueOf(verify.status()) is safe because the adapter's canonical status
        // strings ("FAILED"/"ABANDONED") deliberately EQUAL the PaymentStatus enum
        // names — this coupling is load-bearing (normalizeStatus in PaystackService
        // must keep mapping to these exact spellings, and PaymentStatus must keep
        // them, or this valueOf throws).
        if (!"SUCCESSFUL".equals(verify.status())) {
            if ("FAILED".equals(verify.status()) || "ABANDONED".equals(verify.status())) {
                payment.setStatus(PaymentStatus.valueOf(verify.status()));
                payment.setAuthorizationUrl(null);
                paymentRepository.save(payment);
                log.info("confirmPayment: reference={} verified {} — payment marked {}",
                        reference, verify.status(), verify.status());
            } else {
                log.warn("confirmPayment: reference={} verified status={} — leaving PENDING",
                        reference, verify.status());
            }
            return;
        }

        // Amount check (defense against a tampered/wrong charge): the verified
        // amount must match exactly what we recorded as due on this Payment (the
        // buyer total: item price + buyer fee). compareTo, not equals, so scale
        // differences (e.g. 10100 vs 10100.00) don't false-trip. Mismatch: do NOT
        // fund — log loudly and leave PENDING for manual reconciliation.
        if (verify.amount() == null
                || verify.amount().compareTo(payment.getAmount()) != 0) {
            log.error("confirmPayment AMOUNT MISMATCH: reference={} verifiedAmount={} "
                            + "expectedAmount={} — NOT funding, payment left PENDING",
                    reference, verify.amount(), payment.getAmount());
            return;
        }

        Instant now = Instant.now();

        // Charged-but-not-fundable guard. A real timeline reaches here: buyer
        // initiates (Payment PENDING) → the counterparty unilaterally cancels the
        // still-ACCEPTED transaction (TransactionService cancel path) → the buyer
        // pays on Paystack anyway → this confirm arrives. The charge is REAL, but
        // the transaction is no longer ACCEPTED, so we must not create escrow on a
        // cancelled deal. We record the truth (the money WAS taken — mark the
        // Payment SUCCESSFUL + paidAt so the row is honest), then record an
        // automatic FULL refund of the buyer total and tell the buyer. Nothing was
        // delivered and no escrow was ever held, so no fee-policy split applies -
        // the buyer gets back every naira they paid (agreed + buyer fee =
        // payment.getAmount()). recordRefundFor runs in THIS transaction, so the
        // Payment-SUCCESSFUL write and the refund record commit together; it re-
        // finds this now-SUCCESSFUL payment (the only SUCCESSFUL payment on the tx)
        // to read the ALARINA- origin reference, so the refund is real (POSTed by
        // the sweep), not a manual reconciliation.
        if (tx.getStatus() != TransactionStatus.ACCEPTED) {
            payment.setStatus(PaymentStatus.SUCCESSFUL);
            payment.setPaidAt(now);
            payment.setAuthorizationUrl(null);
            paymentRepository.save(payment);

            String refundReason = "Charge landed on a transaction no longer ACCEPTED "
                    + "(cancelled after payment was initiated). Nothing was delivered and no "
                    + "escrow was held, so the full buyer total is refunded.";
            com.alarina.model.entity.Refund refund =
                    refundService.recordRefundFor(tx, payment.getAmount(), refundReason);

            log.error("CHARGED-BUT-NOT-FUNDED: reference={} txId={} status={} — a real charge "
                            + "landed on a transaction no longer ACCEPTED (likely cancelled after "
                            + "initiate). Payment recorded SUCCESSFUL; NO escrow created; a full "
                            + "auto-refund of NGN {} was recorded (refundId={}) and will be sent "
                            + "to the buyer's original payment method by the refund sweep.",
                    reference, tx.getId(), tx.getStatus(), payment.getAmount(), refund.getId());

            notificationService.createInAppAndEmailNotification(
                    tx.getBuyer(),
                    "Payment received - refund on the way",
                    "We received your payment of NGN " + payment.getAmount() + " for \""
                            + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "), but "
                            + "this transaction had already been cancelled, so it could not be "
                            + "funded. A full refund of NGN " + payment.getAmount() + " has been "
                            + "started automatically to your original payment method. Card "
                            + "refunds can take a few business days to appear.");
            return;
        }

        // Complete the payment row. Null the checkout URL - the payment has
        // settled, so the stored authorization URL is spent (and would be a dead
        // link). Keeps the field honest per its contract.
        payment.setStatus(PaymentStatus.SUCCESSFUL);
        payment.setPaidAt(now);
        payment.setAuthorizationUrl(null);
        paymentRepository.save(payment);

        // Create the escrow record (HELD, holding the agreed amount — the fee is
        // not escrowed). Same shape fundEscrow created.
        EscrowRecord escrow = new EscrowRecord();
        escrow.setTransaction(tx);
        escrow.setHeldAmount(tx.getAgreedAmount());
        escrow.setStatus(EscrowStatus.HELD);
        escrow.setHeldAt(now);
        EscrowRecord savedEscrow = escrowRecordRepository.save(escrow);

        // Advance the transaction state: ACCEPTED → PAID.
        tx.setStatus(TransactionStatus.PAID);
        tx.setPaidAt(now);
        transactionRepository.save(tx);

        log.info("Escrow funded via Paystack: reference={}, txId={}, paymentId={}, escrowId={}, "
                        + "amount={}", reference, tx.getId(), payment.getId(), savedEscrow.getId(),
                payment.getAmount());

        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Payment Received",
                "The buyer funded escrow for \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + "). You can now dispatch the item.");
    }

    // ── Seller pays the platform fee: real inbound charge before dispatch ──

    /**
     * Starts a real Paystack charge for the SELLER's platform fee on a PAID
     * transaction and returns the hosted-checkout URL. The platform-fee analogue
     * of initiatePayment (buyer funding): funding-shaped, but the payer is the
     * seller, the amount is the seller fee (calculateSellerFee — the SAME math
     * completion uses, so one source of truth for the fee), the purpose is
     * SELLER_PLATFORM_FEE, and it charges from PAID rather than ACCEPTED. The seller must
     * complete this before confirmDispatch will let them dispatch (Part 3 gate).
     *
     * <p>PURPOSE-SCOPED REUSE/ABANDON (pin): unlike funding, this must NEVER touch
     * a funding Payment. The reuse loop considers only SELLER_PLATFORM_FEE PENDING rows,
     * and the abandon helper abandons only SELLER_PLATFORM_FEE PENDING rows — so a stale
     * funding checkout URL can't be served as the fee checkout, and a legitimate
     * funding row can't be abandoned by the fee flow. (The funding flow is safe
     * from the reverse by state-disjointness: it runs at ACCEPTED, this at PAID.)
     *
     * <p>Not @Transactional (funding pin): plain-read gates, a small transactional
     * abandon of stale SELLER_PLATFORM_FEE PENDING rows, the Paystack initialize with NO
     * transaction open, then a small transactional save of the new Payment.
     */
    public String initiateSellerPlatformFee(Long txId, User seller) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));
        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can pay the platform fee");
        }
        if (tx.getStatus() != TransactionStatus.PAID) {
            throw new InvalidStateException(
                    "The platform fee can only be paid from PAID state. Current: "
                            + tx.getStatus());
        }
        // Already paid? Nothing to do — the seller can dispatch. Guard so a repeat
        // click after a confirmed fee doesn't start a second charge.
        if (hasConfirmedSellerPlatformFee(tx)) {
            throw new InvalidStateException(
                    "The platform fee for this transaction has already been paid.");
        }

        // Reuse: an existing SELLER_PLATFORM_FEE PENDING payment WITH a stored checkout
        // URL — redirect to the same Paystack checkout. Purpose-checked so a
        // funding PENDING row's URL is never served here.
        for (Payment existing : paymentRepository.findByTransaction(tx)) {
            if (existing.getPurpose() == com.alarina.model.enums.PaymentPurpose.SELLER_PLATFORM_FEE
                    && existing.getStatus() == PaymentStatus.PENDING
                    && existing.getAuthorizationUrl() != null
                    && !existing.getAuthorizationUrl().isBlank()) {
                log.info("initiateSellerPlatformFee reuse: txId={} reusing PENDING fee payment {} URL",
                        txId, existing.getId());
                return existing.getAuthorizationUrl();
            }
        }

        // Abandon any stale SELLER_PLATFORM_FEE PENDING rows (own tx), before the HTTP call.
        self.abandonStalePendingSellerPlatformFees(tx.getId());

        // The seller fee — the SAME calculation completion uses. kobo-exact by
        // construction (calculateSellerFee is setScale(2)).
        BigDecimal sellerFee = transactionFeeService.calculateSellerFee(tx.getAgreedAmount());

        // A fresh, unique reference, tagged SELLER_PLATFORM_FEE so it is human-distinguishable
        // from a funding ALARINA- reference. Still ALARINA-prefixed.
        String reference = "ALARINA-SELLERFEE-" + txId + "-"
                + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        String callbackUrl = publicBaseUrl + "/payments/" + txId + "/platform-fee/callback";

        PaystackInitializeResponse init = paystackService.initializePayment(
                new PaystackInitializeRequest(sellerFee, seller.getEmail(), reference, callbackUrl));

        self.createPendingSellerPlatformFeePayment(tx.getId(), init.reference(), sellerFee,
                init.authorizationUrl());

        log.info("initiateSellerPlatformFee: txId={} reference={} amount={} — PENDING fee payment "
                + "created, redirecting to checkout", txId, init.reference(), sellerFee);

        return init.authorizationUrl();
    }

    /**
     * Marks any SELLER_PLATFORM_FEE PENDING payments on a transaction ABANDONED, in its
     * own boundary. The purpose-scoped twin of abandonStalePendingPayments — it
     * touches ONLY platform-fee rows, never a funding row, so the fee flow can
     * never abandon a legitimate funding PENDING payment.
     */
    @Transactional(rollbackFor = Exception.class)
    public void abandonStalePendingSellerPlatformFees(Long txId) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));
        for (Payment p : paymentRepository.findByTransaction(tx)) {
            if (p.getPurpose() == com.alarina.model.enums.PaymentPurpose.SELLER_PLATFORM_FEE
                    && p.getStatus() == PaymentStatus.PENDING) {
                p.setStatus(PaymentStatus.ABANDONED);
                p.setAuthorizationUrl(null);
                paymentRepository.save(p);
                log.info("Abandoned stale PENDING platform-fee payment {} on txId={}",
                        p.getId(), txId);
            }
        }
    }

    /**
     * Creates and saves a PENDING SELLER_PLATFORM_FEE Payment, in its own boundary. The
     * platform-fee twin of createPendingPayment — identical shape, but stamps
     * purpose = SELLER_PLATFORM_FEE so the routing fork in confirmPayment sends its
     * confirmation to confirmSellerPlatformFeePayment, and the refund origin lookup
     * (FUNDING-only) never selects it.
     */
    @Transactional(rollbackFor = Exception.class)
    public void createPendingSellerPlatformFeePayment(Long txId, String reference, BigDecimal amount,
                                                      String authorizationUrl) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));
        Payment payment = new Payment();
        payment.setTransaction(tx);
        payment.setGatewayReference(reference);
        payment.setAmount(amount);
        payment.setStatus(PaymentStatus.PENDING);
        payment.setPurpose(com.alarina.model.enums.PaymentPurpose.SELLER_PLATFORM_FEE);
        payment.setAuthorizationUrl(authorizationUrl);
        paymentRepository.save(payment);
    }

    /**
     * Confirms a seller's SELLER_PLATFORM_FEE charge (Phase 7 fee restructure). The
     * platform-fee twin of the funding branch of confirmPayment, reached via the
     * routing fork there. confirmPayment has already row-locked the Payment and
     * passed the idempotency gate (only a PENDING fee payment reaches here), so a
     * duplicate webhook/callback is a no-op before this runs.
     *
     * <p>Verify with Paystack (source of truth), amount-check against the stored
     * fee, then branch on transaction state:
     * <ul>
     *   <li>tx PAID (normal) → mark the fee Payment SUCCESSFUL and record the
     *       seller's fee row here, stamped paid. This is the ONE place the seller
     *       fee row is written under the new model — completion's discriminator
     *       (Part 3) skips it when a confirmed platform fee exists. Notify the
     *       seller they can now dispatch.</li>
     *   <li>tx NOT PAID (charged-but-fee-not-usable guard) → the deal died
     *       (cancelled/resolved) before dispatch, but the fee charge landed. Record
     *       the truth (Payment SUCCESSFUL — money WAS taken), write NO fee row (no
     *       dispatch means no seller fee stands), and notify admins to refund the
     *       fee by hand via the Paystack dashboard. The automated seller-fee refund
     *       is a registered follow-up; the policy (fee is owed back) stands now.</li>
     * </ul>
     * Not funding: creates NO escrow and never touches the funding payment.
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmSellerPlatformFeePayment(String reference) {
        Payment payment = paymentRepository.findByGatewayReferenceForUpdate(reference)
                .orElseThrow(() -> new PermanentPaymentException(
                        "No platform-fee payment found for gateway reference: " + reference));

        if (payment.getStatus() != PaymentStatus.PENDING) {
            log.info("confirmSellerPlatformFeePayment no-op: reference={} already {}",
                    reference, payment.getStatus());
            return;
        }

        Transaction tx = payment.getTransaction();

        PaystackVerifyResponse verify = paystackService.verifyPayment(reference);

        if (!"SUCCESSFUL".equals(verify.status())) {
            if ("FAILED".equals(verify.status()) || "ABANDONED".equals(verify.status())) {
                payment.setStatus(PaymentStatus.valueOf(verify.status()));
                payment.setAuthorizationUrl(null);
                paymentRepository.save(payment);
                log.info("confirmSellerPlatformFeePayment: reference={} verified {} — fee payment "
                        + "marked {}", reference, verify.status(), verify.status());
            } else {
                log.warn("confirmSellerPlatformFeePayment: reference={} verified status={} — leaving "
                        + "PENDING", reference, verify.status());
            }
            return;
        }

        if (verify.amount() == null
                || verify.amount().compareTo(payment.getAmount()) != 0) {
            log.error("confirmSellerPlatformFeePayment AMOUNT MISMATCH: reference={} verifiedAmount={} "
                            + "expectedAmount={} — NOT recording, fee payment left PENDING",
                    reference, verify.amount(), payment.getAmount());
            return;
        }

        Instant now = Instant.now();

        // Charged-but-fee-not-usable guard: the fee charge confirmed, but the
        // transaction is no longer PAID (the deal was cancelled or resolved before
        // dispatch). Record the money truth, write NO seller fee row (no dispatch =
        // no fee stands), and hand a manual refund to admins. Log the ACTUAL status.
        if (tx.getStatus() != TransactionStatus.PAID) {
            payment.setStatus(PaymentStatus.SUCCESSFUL);
            payment.setPaidAt(now);
            payment.setAuthorizationUrl(null);
            paymentRepository.save(payment);

            log.error("SELLER-PLATFORM-FEE CHARGED BUT NOT USABLE: reference={} txId={} status={} — the "
                            + "seller's fee charge confirmed on a transaction no longer PAID "
                            + "(cancelled/resolved before dispatch). Fee payment recorded "
                            + "SUCCESSFUL; NO seller fee row written; admins notified to refund "
                            + "the fee manually via the Paystack dashboard.",
                    reference, tx.getId(), tx.getStatus());

            for (User admin : userRepository.findByRole(com.alarina.model.enums.UserRole.ADMIN)) {
                notificationService.createInAppNotification(admin,
                        "Platform fee charged on a dead deal - manual refund needed",
                        "The seller's platform fee of NGN " + payment.getAmount()
                                + " was charged for Transaction ID: " + tx.getId() + ", but the "
                                + "transaction is " + tx.getStatus() + " (no longer awaiting "
                                + "dispatch), so no dispatch happened and the fee is not owed. "
                                + "Refund NGN " + payment.getAmount() + " to the seller by hand "
                                + "through the Paystack dashboard. (Payment reference: "
                                + reference + ")");
            }
            return;
        }

        // Normal: the fee charge confirmed on a PAID transaction. Record the money
        // and the seller fee row (the ONE place it is written under the new model),
        // then tell the seller they can dispatch.
        payment.setStatus(PaymentStatus.SUCCESSFUL);
        payment.setPaidAt(now);
        payment.setAuthorizationUrl(null);
        paymentRepository.save(payment);

        BigDecimal sellerFee = transactionFeeService.calculateSellerFee(tx.getAgreedAmount());
        transactionFeeService.recordFee(tx, FeePayer.SELLER, sellerFee, true);

        log.info("Platform fee confirmed: reference={} txId={} amount={} — seller fee row "
                + "recorded, seller may now dispatch.", reference, tx.getId(), payment.getAmount());

        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Platform fee received - you can now dispatch",
                "We received your platform fee of NGN " + payment.getAmount() + " for \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "). You can "
                        + "now dispatch the item from your transaction page.");
    }

    /**
     * Whether the seller's platform fee is confirmed paid for a transaction: a
     * SUCCESSFUL SELLER_PLATFORM_FEE payment exists. THE single source of truth for that
     * fact (ruling: implicit recording — no sellerPlatformFeePaidAt column). The
     * platform-fee initiate guard, the confirmDispatch gate (Part 3), the
     * completion discriminator (Part 3), and the seller UI (Part 4) ALL read this
     * one method, so button visibility, the write-guard, and the payout can never
     * disagree — the same one-source-of-truth-predicate discipline canRate uses.
     */
    public boolean hasConfirmedSellerPlatformFee(Transaction tx) {
        return paymentRepository.existsByTransactionAndPurposeAndStatus(
                tx, com.alarina.model.enums.PaymentPurpose.SELLER_PLATFORM_FEE,
                PaymentStatus.SUCCESSFUL);
    }

    // ── Seller dispatches: PAID → DISPATCHED ────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public Transaction confirmDispatch(Long txId, User seller, DispatchRequest details,
                                       String trackingNumber, String courierName) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can confirm dispatch");
        }
        if (tx.getStatus() != TransactionStatus.PAID) {
            throw new InvalidStateException(
                    "Transaction can only be dispatched from PAID state. Current: "
                            + tx.getStatus());
        }

        // A pending mutual-cancellation request freezes the transaction: the
        // seller can't dispatch until it's accepted (the deal ends) or
        // declined/withdrawn (the freeze lifts).
        if (cancellationService.hasPendingRequest(tx)) {
            throw new InvalidStateException(
                    "There is a pending cancellation request on this transaction. "
                            + "Respond to it before dispatching.");
        }

        // An active dispute likewise freezes dispatch: while a dispute is OPEN
        // or UNDER_REVIEW the lifecycle must not advance until an admin
        // resolves it. The seller's dispatch card is hidden in the UI, but the
        // server enforces it too — mirroring the confirm-receipt and
        // confirm-collection dispute guards.
        if (disputeService.activeDisputeForTransaction(tx).isPresent()) {
            throw new InvalidStateException(
                    "This transaction is under dispute; you can't dispatch until the "
                            + "dispute is resolved.");
        }

        // Platform-fee gate (Phase 7 fee restructure): the seller must have paid
        // their platform fee as a confirmed charge before dispatching. Reads the
        // shared hasConfirmedSellerPlatformFee predicate — the SAME fact the seller UI
        // uses to gate the Pay/Dispatch buttons and completeInternal uses to
        // decide the payout, so the button, this guard, and the payout can't
        // drift. Checked after the freeze gates (cancellation/dispute surface
        // first) and before the mode-specific mechanics (paying the fee is a
        // precondition to the whole dispatch action). Deliberately applies to
        // in-flight deals too: a transaction already PAID when this feature
        // shipped has no confirmed platform fee and must pay it before dispatching
        // — dispatch hasn't happened yet, so the new model's line (fee due at
        // dispatch) applies. Ruled (a), no grandfathering.
        if (!hasConfirmedSellerPlatformFee(tx)) {
            throw new InvalidStateException(
                    "You must pay the platform platform fee before you can dispatch this "
                            + "item. Pay it from your transaction page, then dispatch.");
        }

        // LOCAL_DISPATCH cannot be dispatched until BOTH parties have
        // consented. (STANDARD_COURIER / PICKUP need no consent.) Without
        // this gate the S3.1b consent flow would only record intent, not
        // enforce it.
        if (tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH
                && !(tx.isBuyerDispatchConsented() && tx.isSellerDispatchConsented())) {
            throw new InvalidStateException(
                    "Both the buyer and seller must consent to Local Dispatch before "
                            + "the item can be dispatched.");
        }

        // STANDARD_COURIER: capture the courier + tracking number. The create
        // form promises a tracking number at dispatch, so it's required here.
        // This is the only place that sets it, keeping the entity's tracking
        // invariant satisfied for new dispatches.
        if (tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER) {
            if (trackingNumber == null || trackingNumber.isBlank()) {
                throw new EntityValidationException(
                        "A tracking number is required to dispatch a Standard Courier shipment.");
            }
            // Normalise once: trim, then uppercase. Uppercasing means the app
            // check and MySQL's case-insensitive default collation apply the
            // same rule, so "ab12..." and "AB12..." are the one number at both
            // the application and the unique-constraint layers.
            String normalisedTracking = trackingNumber.trim().toUpperCase(java.util.Locale.ROOT);

            // Format gate: 10-20 letters/digits (real courier numbers, e.g. UPS
            // "1Z..." or DHL, are alphanumeric). Blocks junk before it is stored.
            if (!normalisedTracking.matches("^[A-Z0-9]{10,20}$")) {
                throw new EntityValidationException(
                        "A tracking number must be 10 to 20 letters or numbers.");
            }

            // Uniqueness: no OTHER transaction may already carry this number.
            // Excludes this transaction so re-confirming its own dispatch is fine.
            if (transactionRepository.existsByTrackingNumberAndIdNot(
                    normalisedTracking, tx.getId())) {
                throw new EntityValidationException(
                        "This tracking number is already linked to another transaction.");
            }

            tx.setTrackingNumber(normalisedTracking);
            if (courierName != null && !courierName.isBlank()) {
                tx.setCourierName(courierName.trim());
            }
        }

        // LOCAL_DISPATCH records a carrier + issues a delivery code (buyer reveals
        // it to the rider). PICKUP issues a collection code with no carrier record
        // (buyer gives it to the seller at collection). Both reuse the same
        // DeliveryConfirmation machinery; createConfirmation needs no ManualDelivery.
        String deliveryCodeToNotify = null;
        String identityCodeToNotify = null;
        String pickupCodeToNotify = null;

        if (tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH) {
            manualDeliveryService.createDelivery(tx, details);
            DeliveryConfirmation confirmation = manualDeliveryService.createConfirmation(tx);
            deliveryCodeToNotify = confirmation.getDeliveryCode();
            // The identity code is the rider's doorstep identity check (LOCAL_DISPATCH
            // only). PICKUP has no rider, so its identity code - though generated - is
            // deliberately not surfaced.
            identityCodeToNotify = confirmation.getIdentityCode();
        } else if (tx.getDeliveryMode() == DeliveryMode.PICKUP) {
            DeliveryConfirmation confirmation = manualDeliveryService.createConfirmation(tx);
            pickupCodeToNotify = confirmation.getDeliveryCode();
        }

        tx.setStatus(TransactionStatus.DISPATCHED);
        tx.setDispatchedAt(Instant.now());
        Transaction saved = transactionRepository.save(tx);

        log.info("Transaction dispatched: txId={}, mode={}", txId, tx.getDeliveryMode());

        // PICKUP is "ready for collection" rather than dispatched — title it so.
        String dispatchedTitle = (tx.getDeliveryMode() == DeliveryMode.PICKUP)
                ? "Item Ready for Collection" : "Item Dispatched";

        String dispatchedBody;
        if (tx.getDeliveryMode() == DeliveryMode.PICKUP) {
            dispatchedBody = "\"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                    + ") is ready for you to collect from the seller in person.";
        } else {
            dispatchedBody = "The seller dispatched \"" + tx.getItemTitle()
                    + "\" (Transaction ID: " + tx.getId() + "). Expect delivery soon.";
        }

        if (tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER) {
            dispatchedBody += " Once it arrives, confirm receipt to start your inspection "
                    + "window. If no one acts within " + EscrowConstants.DELIVERY_GRACE_HOURS
                    + " hours after the delivery deadline, we'll warn both of you, then complete "
                    + "the transaction automatically " + EscrowConstants.AUTO_COMPLETE_WARNING_HOURS
                    + " hours later unless you confirm or raise a dispute.";
            if (tx.getTrackingNumber() != null) {
                dispatchedBody += " Track it with "
                        + (tx.getCourierName() != null ? tx.getCourierName() + ", " : "")
                        + "tracking number " + tx.getTrackingNumber() + ".";
            }
        } else if (tx.getDeliveryMode() == DeliveryMode.PICKUP) {
            // PICKUP: the seller confirms collection with the buyer's code. Give the
            // code to the seller ONLY after inspecting — entering it releases payment.
            dispatchedBody += " When you collect, give the seller your collection code"
                    + " (below) ONLY after you have inspected the item and are satisfied —"
                    + " the seller enters it to release your payment. Funds are not released"
                    + " automatically; if you go silent past the deadline, the platform will"
                    + " hold the transaction for review.";
        } else {
            // LOCAL_DISPATCH: no external delivery proof; the buyer confirms with a code.
            dispatchedBody += " You must confirm receipt to release the funds. They are "
                    + "not released automatically — if you go silent past the delivery "
                    + "deadline, the platform will hold the transaction for review.";
        }
        // LOCAL_DISPATCH: fold BOTH codes into the buyer's dispatch message. The
        // identity code is what the buyer shows the rider at the door (identity
        // check); the delivery code is the buyer's PRIVATE release key, entered on
        // the platform after receipt - never given to the rider.
        if (identityCodeToNotify != null) {
            dispatchedBody += " When the rider arrives, show them your identity code "
                    + identityCodeToNotify + " so they can confirm you are the right "
                    + "recipient before handing over the item.";
        }
        if (deliveryCodeToNotify != null) {
            dispatchedBody += " After you have received and checked the item, enter your "
                    + "delivery code " + deliveryCodeToNotify + " on your transaction page to "
                    + "release payment. Keep it private - it is your release key, not for the "
                    + "rider (the rider only needs the identity code above).";
        }
        // PICKUP: fold the collection code into the message too.
        if (pickupCodeToNotify != null) {
            dispatchedBody += " Your collection code is " + pickupCodeToNotify + ".";
        }
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(), dispatchedTitle, dispatchedBody);

        if (deliveryCodeToNotify != null) {
            // Buyer's private release key - corrected copy (entered on the platform,
            // NOT given to the rider).
            notificationService.createInAppAndEmailNotification(
                    tx.getBuyer(),
                    "Delivery Code Issued",
                    "Your delivery code for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                            + ") is: " + deliveryCodeToNotify
                            + ". After you receive and check the item, enter this code on your "
                            + "transaction page to release payment. Keep it private - it is your "
                            + "release key, not for the rider.");
        }

        if (identityCodeToNotify != null) {
            // Buyer's copy of the identity code (shown to the rider at the door).
            notificationService.createInAppAndEmailNotification(
                    tx.getBuyer(),
                    "Identity Code Issued",
                    "Your identity code for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                            + ") is: " + identityCodeToNotify
                            + ". Show this code to the dispatch rider when they deliver - it "
                            + "confirms you are the right recipient. This is different from your "
                            + "delivery code, which you enter yourself to release payment.");
            // Seller's copy of the identity code (given to the rider at dispatch).
            notificationService.createInAppAndEmailNotification(
                    tx.getSeller(),
                    "Identity Code for Your Rider",
                    "Give this identity code to your dispatch rider for \"" + tx.getItemTitle()
                            + "\" (Transaction ID: " + tx.getId() + "): " + identityCodeToNotify
                            + ". The rider checks it with the buyer at delivery to confirm they "
                            + "are handing the item to the right person.");
        }

        if (pickupCodeToNotify != null) {
            notificationService.createInAppAndEmailNotification(
                    tx.getBuyer(),
                    "Collection Code Issued",
                    "Your collection code for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                            + ") is: " + pickupCodeToNotify
                            + ". Give this code to the seller when you collect the item — ONLY "
                            + "after you have inspected it and are satisfied, as it releases "
                            + "your payment.");
        }

        return saved;
    }

    // ── Buyer confirms receipt: DISPATCHED → DELIVERED → COMPLETED ──────

    /**
     * Buyer confirms they received the item. We transition to DELIVERED —
     * which opens the inspection window — and STOP there. The escrow stays
     * HELD; the funds are NOT released at confirmation. The deal sits in
     * DELIVERED (inspecting) until either the buyer requests a return within
     * the window, or the inspection-window expiry monitor completes it and
     * releases the funds. (A separate monitor still handles the case where the
     * buyer never confirms at all — the pre-confirmation grace path.)
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction confirmReceipt(Long txId, User buyer, String deliveryCode,
                                      String clientIp) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException("Only the buyer can confirm receipt");
        }
        if (tx.getStatus() != TransactionStatus.DISPATCHED) {
            throw new InvalidStateException(
                    "Transaction can only confirm receipt from DISPATCHED state. Current: "
                            + tx.getStatus());
        }
        // PICKUP completes via the seller's confirm-collection (with the buyer's
        // code), not a buyer confirm-receipt. Guard it server-side; the buyer UI
        // shows a collection note rather than a confirm button for PICKUP.
        if (tx.getDeliveryMode() == DeliveryMode.PICKUP) {
            throw new InvalidStateException(
                    "For a Pickup, the seller confirms collection with your code — "
                            + "there is no buyer confirm-receipt step.");
        }

        // A dispute pauses the buyer's confirmation only if the BUYER raised it
        // AND it is not on hold. A SELLER-raised dispute is the seller
        // complaining the buyer won't confirm, so confirming here is exactly the
        // resolution (seller's favour). A DEFERRED (on-hold) dispute exists
        // precisely to let an in-transit item arrive — so if it now has, the
        // buyer confirming closes it in the seller's favour too, even one the
        // buyer raised. Either way we close it once the transaction completes.
        Dispute disputeToClose = null;
        java.util.Optional<Dispute> activeDispute =
                disputeService.activeDisputeForTransaction(tx);
        if (activeDispute.isPresent()) {
            Dispute d = activeDispute.get();
            boolean buyerRaised = d.getRaisedBy().getId().equals(buyer.getId());
            boolean onHold = d.getStatus() == DisputeStatus.DEFERRED;
            if (buyerRaised && !onHold) {
                throw new InvalidStateException(
                        "You raised a dispute on this transaction; an admin will resolve it. "
                                + "You can't confirm receipt while your own dispute is open.");
            }
            disputeToClose = d;
        }

        // For LOCAL_DISPATCH, the code is required and must match
        if (tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH) {
            if (deliveryCode == null || deliveryCode.isBlank()) {
                throw new EntityValidationException(
                        "Delivery code is required to confirm receipt of "
                                + "a LOCAL_DISPATCH transaction");
            }
            manualDeliveryService.verifyCode(txId, deliveryCode, buyer, clientIp);
            manualDeliveryService.markDeliveryCompleted(txId);
        }

        Instant now = Instant.now();
        tx.setStatus(TransactionStatus.DELIVERED);
        tx.setDeliveredAt(now);
        Transaction delivered = transactionRepository.save(tx);

        // Confirmation opens the inspection window — it does NOT complete the deal
        // or release funds. The escrow stays HELD; the inspection-window expiry
        // monitor completes the deal later if the buyer raises no return.

        // A seller-raised or on-hold dispute is resolved by the confirmation
        // itself — the seller's grievance was that the buyer wouldn't confirm, and
        // the buyer has now confirmed. This is independent of the money, which
        // stays held for inspection. It also clears the one-active-dispute slot so
        // the buyer can raise an inspection-window return if needed.
        if (disputeToClose != null) {
            disputeService.resolveOnBuyerConfirmation(disputeToClose);
        }
        return delivered;
    }

    // ── Seller confirms PICKUP collection: DISPATCHED → DELIVERED → COMPLETED ──

    /**
     * Seller confirms in-person collection of a PICKUP transaction by entering
     * the buyer's collection code, completing the transaction and releasing the
     * escrow in one step. The code is held by the buyer and given to the seller
     * only after the buyer has inspected and accepted the item, so it both proves
     * the collector is the legitimate buyer and serves as the buyer's release
     * authorization. Mirrors the buyer's code-confirm for LOCAL_DISPATCH, with the
     * seller as the verifier. No ManualDelivery row exists for PICKUP, so only the
     * DeliveryConfirmation code is verified (markDeliveryCompleted is not called).
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction confirmPickupCollection(Long txId, User seller, String collectionCode,
                                               String clientIp) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can confirm collection");
        }
        if (tx.getDeliveryMode() != DeliveryMode.PICKUP) {
            throw new InvalidStateException(
                    "Collection confirmation applies only to Pickup transactions.");
        }
        if (tx.getStatus() != TransactionStatus.DISPATCHED) {
            throw new InvalidStateException(
                    "Collection can only be confirmed from DISPATCHED state. Current: "
                            + tx.getStatus());
        }
        // Block while any dispute is active — a buyer-raised dispute is an open
        // complaint, and a seller-raised one must be resolved by an admin rather
        // than by the seller self-completing. (Happy-path pickups have no dispute.)
        if (disputeService.activeDisputeForTransaction(tx).isPresent()) {
            throw new InvalidStateException(
                    "This transaction is under dispute; collection can't be confirmed "
                            + "until the dispute is resolved.");
        }
        if (collectionCode == null || collectionCode.isBlank()) {
            throw new EntityValidationException(
                    "The buyer's collection code is required to confirm collection.");
        }

        // Verifies the code against the DeliveryConfirmation (throws on mismatch,
        // incrementing the failed-attempts counter).
        manualDeliveryService.verifyCode(txId, collectionCode, seller, clientIp);

        Instant now = Instant.now();
        tx.setStatus(TransactionStatus.DELIVERED);
        tx.setDeliveredAt(now);
        transactionRepository.save(tx);

        log.info("Pickup collection confirmed by seller: txId={}", txId);

        return completeInternal(tx);
    }

    // ── Final transition: DELIVERED → COMPLETED ─────────────────────────

    /**
     * Completes a transaction already in DELIVERED state, in its own
     * transactional boundary. Retained as the general DELIVERED → COMPLETED
     * path; the scheduled monitor now auto-completes from DISPATCHED via
     * {@link #autoCompleteDispatched(Long)}. Re-fetches the transaction to
     * guarantee a managed entity in this transaction's session.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction completeTransaction(Long txId) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        if (tx.getStatus() != TransactionStatus.DELIVERED) {
            throw new InvalidStateException(
                    "Transaction can only be completed from DELIVERED state. Current: "
                            + tx.getStatus());
        }
        return completeInternal(tx);
    }

    /**
     * Auto-completes a transaction whose buyer never confirmed within the
     * grace window: DISPATCHED → DELIVERED → COMPLETED in a single boundary.
     * Only the scheduled monitor calls this, and only for STANDARD_COURIER
     * past the grace with no active dispute. Re-fetches and re-checks the
     * state, so a buyer confirmation that landed first (already advancing the
     * status past DISPATCHED) makes this a safe no-op rather than a double
     * release.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction autoCompleteDispatched(Long txId) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        if (tx.getStatus() != TransactionStatus.DISPATCHED) {
            throw new InvalidStateException(
                    "Auto-complete expects DISPATCHED state. Current: " + tx.getStatus());
        }

        Instant now = Instant.now();
        tx.setStatus(TransactionStatus.DELIVERED);
        tx.setDeliveredAt(now);
        transactionRepository.save(tx);

        log.info("Auto-releasing transaction {} — buyer did not confirm within the grace window",
                txId);

        return completeInternal(tx);
    }

    /**
     * Shared completion logic. Caller must guarantee the transaction
     * is DELIVERED and the call is inside an @Transactional boundary.
     */
    private Transaction completeInternal(Transaction tx) {
        Instant now = Instant.now();

        // Release the escrow
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No escrow record for transaction " + tx.getId()
                                + " — fundEscrow was not called"));
        escrow.setStatus(EscrowStatus.RELEASED);
        escrow.setReleasedAt(now);
        escrowRecordRepository.save(escrow);

        // Whether the seller paid their platform fee as a separate confirmed
        // charge before dispatch (new model) vs the legacy model where the fee is
        // netted out of the payout at completion. THE single source of truth for
        // this switch — the same predicate the confirmDispatch gate and the seller
        // UI read — so dispatch enforcement, the payout, and the fee ledger can
        // never disagree.
        boolean sellerPaidFeeAtDispatch = hasConfirmedSellerPlatformFee(tx);

        // Buyer fee row: recorded at completion in BOTH models (the buyer always
        // pays their half upfront with the funding charge; this row is the ledger
        // entry for it).
        BigDecimal buyerFee = transactionFeeService.calculateBuyerFee(tx.getAgreedAmount());
        transactionFeeService.recordFee(tx, FeePayer.BUYER, buyerFee, true);

        // Seller fee row: written HERE only in the legacy model. In the new model
        // it was already written in confirmSellerPlatformFeePayment when the fee charge
        // confirmed, so completion must NOT write a second one (one fee row per
        // side, stamped when the money moved).
        BigDecimal sellerFee = transactionFeeService.calculateSellerFee(tx.getAgreedAmount());
        if (sellerPaidFeeAtDispatch) {
            // New model: the seller fee row exists already. Assert the invariant —
            // a SUCCESSFUL SELLER_PLATFORM_FEE payment and its SELLER fee row are written
            // in one transaction, so a missing row means that boundary committed
            // half its writes. Decision-neutral: we still follow the predicate (the
            // payment is the switch); this only raises the alarm.
            if (!transactionFeeService.hasPaidSellerFeeRow(tx)) {
                log.error("SELLER-PLATFORM-FEE INVARIANT BROKEN: txId={} has a SUCCESSFUL SELLER_PLATFORM_FEE "
                        + "payment but no SELLER fee row — written in one transaction, must "
                        + "coexist. Proceeding on the payment (the switch); reconcile the ledger "
                        + "by hand.", tx.getId());
            }
        } else {
            // Legacy model: net the fee out at completion — record the seller fee
            // row now, exactly as before this feature.
            transactionFeeService.recordFee(tx, FeePayer.SELLER, sellerFee, true);
        }

        // Advance the transaction state
        tx.setStatus(TransactionStatus.COMPLETED);
        tx.setCompletedAt(now);
        Transaction saved = transactionRepository.save(tx);

        log.info("Transaction completed: txId={}, escrowReleased=true, fees=[buyer={}, seller={}]",
                tx.getId(), buyerFee, sellerFee);

        // ── Seller payout (Phase 7 Stage 2) - RECORD ONLY, no HTTP here ──
        // completeInternal is @Transactional; the Paystack POST /transfer must
        // NOT run inside a DB transaction (funding pin). So completion only
        // CREATES a Payout row; a scheduled sweep initiates the transfer outside
        // any transaction. Idempotent: if a Payout already exists for this tx
        // (a re-entrant completion), don't create a second one.
        if (payoutRepository.findByTransaction(tx).isEmpty()) {
            // AMOUNT (pin), now model-aware. New model (seller paid the fee at
            // dispatch): pay the FULL agreedAmount — the fee was already collected
            // as a separate charge, so the payout must NOT deduct it again. The
            // FeeAgreement's sellerNetAmount is the LEGACY figure (agreedAmount -
            // sellerFee, baked in at tx creation), so it is deliberately BYPASSED
            // here — using it would double-deduct the fee. Legacy model (no
            // platform fee): unchanged — the agreement's sellerNetAmount when it
            // exists, else the agreedAmount - calculateSellerFee fallback (the SAME
            // math that populates the agreement, so pre-Addendum rows pay
            // identically).
            BigDecimal sellerNet;
            if (sellerPaidFeeAtDispatch) {
                sellerNet = tx.getAgreedAmount();
            } else {
                sellerNet = feeAgreementService.findForTransactionId(tx.getId())
                        .map(com.alarina.model.entity.FeeAgreement::getSellerNetAmount)
                        .orElseGet(() -> tx.getAgreedAmount()
                                .subtract(transactionFeeService.calculateSellerFee(tx.getAgreedAmount())));
            }

            User seller = tx.getSeller();
            String recipientCode = seller.getPaystackRecipientCode();

            Payout payout = new Payout();
            payout.setTransaction(tx);
            payout.setAmount(sellerNet);
            if (recipientCode == null || recipientCode.isBlank()) {
                // No recipient at completion: HOLD (pin). Park PENDING_SELLER_SETUP
                // holding the amount; the bank-account confirm handler flips it to
                // QUEUED (snapshotting the fresh recipient) when the seller adds an
                // account. NOT a failure; completion is never blocked on bank setup.
                payout.setStatus(PayoutStatus.PENDING_SELLER_SETUP);
                log.warn("Payout HELD (no recipient): txId={} sellerId={} amount={} - completed, "
                                + "payout parked PENDING_SELLER_SETUP until seller adds a bank account.",
                        tx.getId(), seller.getId(), sellerNet);
            } else {
                // Recipient exists: snapshot it now and QUEUE for the sweep.
                payout.setRecipientCode(recipientCode);
                payout.setStatus(PayoutStatus.QUEUED);
                log.info("Payout QUEUED: txId={} sellerId={} amount={} recipient={} - awaiting "
                        + "sweep initiation.", tx.getId(), seller.getId(), sellerNet, recipientCode);
            }
            payoutRepository.save(payout);
        }

        // Seller's payment-released notification, model-aware. New model (fee
        // paid at dispatch): the seller receives the FULL agreedAmount — say so,
        // and note the fee was already paid at dispatch (do NOT print a "net after
        // fee deduction" line, which would be wrong — nothing was deducted from
        // this payout). Legacy model: the existing agreement-or-fallback message,
        // byte-for-byte (net after fee deduction when an agreement exists, generic
        // otherwise).
        String sellerBody;
        if (sellerPaidFeeAtDispatch) {
            sellerBody = "Funds for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                    + ") have been released to you in full: NGN " + tx.getAgreedAmount()
                    + ". Your platform fee was already paid when you dispatched, so nothing was "
                    + "deducted from this payout.";
        } else {
            sellerBody = feeAgreementService.findForTransactionId(tx.getId())
                    .map(agreement -> "Funds for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                            + ") have been released. Net amount after fee deduction: NGN "
                            + agreement.getSellerNetAmount() + " (platform fee: NGN "
                            + agreement.getSellerFee() + ").")
                    .orElseGet(() -> "Funds for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                            + ") have been released to you.");
        }
        notificationService.createInAppAndEmailNotification(tx.getSeller(),
                "Payment Released", sellerBody);
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Transaction Complete",
                "Transaction \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") is now complete. Thanks for using Alarina!");

        return saved;
    }

    // ── Scheduled inspection-window monitor ─────────────────────────────

    /**
     * Runs every {@link EscrowConstants#MONITOR_INTERVAL_MS}. Auto-releases
     * STANDARD_COURIER transactions still sitting in DISPATCHED once the
     * delivery deadline plus the inspection-window grace has passed
     * (evaluated in WAT), provided the buyer has neither confirmed receipt
     * nor an active dispute. LOCAL_DISPATCH and PICKUP are deliberately
     * excluded — they have no external delivery proof, so a silent buyer
     * there is held for review rather than auto-released to the seller.
     * Each completion runs in its own @Transactional boundary (via
     * self-injection) so one failure doesn't roll back the others.
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 60000)
    public void runInspectionWindowMonitor() {
        Instant now = Instant.now();

        // ── Stage A — warn when the delivery grace has lapsed with no action ──
        // Applies to BOTH warned modes (STANDARD_COURIER and LOCAL_DISPATCH). It
        // sends a one-time warning and stamps graceExpiryWarnedAt, which then both
        // starts the 24-hour auto-completion countdown (courier only, Stage B) and
        // unlocks the seller's own dispute option. PICKUP is excluded — it has no
        // delivery grace (it completes at in-person collection). Carries the SAME
        // exclusions as Stage B: never warn a deal Stage B wouldn't complete.
        List<Long> toWarnIds = transactionRepository.findByStatus(TransactionStatus.DISPATCHED)
                .stream()
                .filter(tx -> tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER
                        || tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH)
                .filter(tx -> tx.getGraceExpiryWarnedAt() == null)
                .filter(tx -> tx.getDeliveryDeadline() != null
                        && now.isAfter(autoReleaseThreshold(tx)))
                .filter(tx -> disputeService.activeDisputeForTransaction(tx).isEmpty())
                .filter(tx -> !returnRequestRepository
                        .existsByTransactionAndDisputeIsNotNullAndStatusIn(
                                tx, ReturnService.IN_PROGRESS_RETURN_STATUSES))
                .map(Transaction::getId)
                .toList();

        log.info("Grace-expiry warning: {} transaction(s) past the delivery grace",
                toWarnIds.size());

        for (Long txId : toWarnIds) {
            try {
                self.warnGraceExpiry(txId);
            } catch (Exception e) {
                log.error("Failed to send grace-expiry warning for transaction {}: {}",
                        txId, e.getMessage(), e);
            }
        }

        // ── Stage B — auto-complete 24h after the warning (STANDARD_COURIER only) ──
        // The courier-only filter lives HERE now (relocated from the old single-stage
        // form): only STANDARD_COURIER auto-completes, because courier tracking is the
        // external proof of delivery that justifies auto-release. LOCAL_DISPATCH was
        // warned in Stage A but is NOT auto-completed — it stays held until someone
        // acts (preserving the "never automatically" promise shown to those buyers).
        // Same exclusions as Stage A. Anchored on graceExpiryWarnedAt (the actual
        // warning) + AUTO_COMPLETE_WARNING_HOURS, not a derived deadline.
        List<Long> overdueIds = transactionRepository.findByStatus(TransactionStatus.DISPATCHED)
                .stream()
                .filter(tx -> tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER)
                .filter(tx -> tx.getGraceExpiryWarnedAt() != null
                        && now.isAfter(tx.getGraceExpiryWarnedAt()
                        .plus(EscrowConstants.AUTO_COMPLETE_WARNING_HOURS, ChronoUnit.HOURS)))
                .filter(tx -> disputeService.activeDisputeForTransaction(tx).isEmpty())
                .filter(tx -> !returnRequestRepository
                        .existsByTransactionAndDisputeIsNotNullAndStatusIn(
                                tx, ReturnService.IN_PROGRESS_RETURN_STATUSES))
                .map(Transaction::getId)
                .toList();

        log.info("Auto-release monitor: {} STANDARD_COURIER transaction(s) past the 24h countdown",
                overdueIds.size());

        for (Long txId : overdueIds) {
            try {
                self.autoCompleteDispatched(txId);
            } catch (Exception e) {
                log.error("Failed to auto-complete transaction {}: {}",
                        txId, e.getMessage(), e);
            }
        }
    }

    /**
     * Stage A of the grace-expiry flow, in its own transactional boundary (via
     * self-injection) so a failure on one transaction doesn't roll back the
     * batch. Re-fetches for a managed entity and re-checks the state that made
     * this transaction eligible — status still DISPATCHED and graceExpiryWarnedAt
     * still null — because a concurrent buyer confirm could have moved it to
     * DELIVERED between the monitor's snapshot and this call (the race guard, and
     * the fires-once guard). Stamps the timestamp and sends the mode-aware warning
     * to both parties: STANDARD_COURIER is told it auto-completes in 24 hours;
     * LOCAL_DISPATCH is told the funds stay held until someone acts.
     */
    @Transactional(rollbackFor = Exception.class)
    public void warnGraceExpiry(Long txId) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        // Race + fires-once guard: only proceed if still DISPATCHED and not yet warned.
        if (tx.getStatus() != TransactionStatus.DISPATCHED
                || tx.getGraceExpiryWarnedAt() != null) {
            return;
        }

        tx.setGraceExpiryWarnedAt(Instant.now());
        transactionRepository.save(tx);

        String itemRef = "\"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + ")";
        String body;
        if (tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER) {
            body = "The delivery grace period for " + itemRef + " has passed. If no one confirms "
                    + "receipt or raises a dispute, this transaction will complete automatically in "
                    + EscrowConstants.AUTO_COMPLETE_WARNING_HOURS + " hours and the funds will be "
                    + "released to the seller.";
        } else {
            body = "The delivery grace period for " + itemRef + " has passed. Please confirm "
                    + "receipt or raise a dispute — the funds stay held until someone acts.";
        }

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(), "Delivery grace period ended", body);
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(), "Delivery grace period ended", body);

        log.info("Grace-expiry warning sent: txId={}, mode={}", txId, tx.getDeliveryMode());
    }

    // ── Detail-page countdown/banner data (Stage 6) ─────────────────────

    /**
     * The countdown and banner data for a transaction's detail page. One record
     * carries everything both the buyer and seller pages need, so the two pages
     * can never disagree. All fields default to null/false and are filled only
     * when they apply to the transaction's current state.
     *
     * <p>graceCountdown* — the pre-confirmation delivery-grace countdown (warned
     * modes only, before the warning fires, and not while a dispute is active).
     * inspectionCountdown* — the post-confirmation inspection-window countdown.
     * autoCompleteMillis — the 24-hour auto-completion deadline after the warning
     * (STANDARD_COURIER only, not while disputed). graceWarned — whether the
     * grace-expiry warning has fired (drives the banner). inspectionWindowOpen —
     * whether the buyer may still request a return.
     */
    /**
     * The single phase a transaction's countdown card is in, so the template can
     * switch on one value instead of re-deriving the state from many nulls.
     * GRACE — the pre-warning delivery-grace countdown. WARNED_COURIER — grace
     * lapsed, a courier deal counting down to auto-completion. WARNED_NO_TIMER —
     * grace lapsed but no auto-completion timer (local-dispatch, which never
     * auto-completes, or a courier whose timer is suppressed by an active
     * dispute). INSPECTION — the post-confirmation inspection window. NONE — no
     * card shown.
     */
    public enum CountdownPhase { GRACE, WARNED_COURIER, WARNED_NO_TIMER, INSPECTION, NONE }

    public record CountdownInfo(
            String graceCountdownText,
            Long graceCountdownMillis,
            String inspectionCountdownText,
            Long inspectionCountdownMillis,
            Long autoCompleteMillis,
            boolean graceWarned,
            boolean inspectionWindowOpen,
            CountdownPhase phase,
            String cardLabel
    ) {}

    /**
     * Builds the countdown/banner data for a transaction's detail page — one
     * shared computation both the buyer and seller detail handlers call, so the
     * two pages can never show different countdowns (the same discipline that
     * keeps the dispute button and its guard aligned). All the deadline arithmetic
     * lives here in WAT (reusing autoReleaseThreshold), never re-derived in a
     * controller or in the browser; the template's JavaScript only ticks the
     * millis this method emits.
     *
     * <p>Two rules this method enforces:
     * <ul>
     *   <li>The pre-warning grace countdown is set ONLY for the warned modes
     *       (STANDARD_COURIER, LOCAL_DISPATCH). A PICKUP deal is DISPATCHED but
     *       has no grace machinery, so it gets no "grace ends in..." countdown.</li>
     *   <li>While a dispute is active the grace countdown and the auto-completion
     *       timer are suppressed (null): the auto-release monitor skips disputed
     *       deals, so promising an automatic completion then would be false.</li>
     * </ul>
     */
    public CountdownInfo countdownFor(Transaction tx) {
        Instant now = Instant.now();
        boolean disputeActive = disputeService.activeDisputeForTransaction(tx).isPresent();
        boolean warned = tx.getGraceExpiryWarnedAt() != null;

        String graceText = null;
        Long graceMillis = null;
        Long autoCompleteMillis = null;
        String inspectionText = null;
        Long inspectionMillis = null;
        boolean inspectionWindowOpen = false;

        if (tx.getStatus() == TransactionStatus.DISPATCHED) {
            boolean warnedMode = tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER
                    || tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH;

            // Pre-warning grace countdown: warned modes only, not once warned, and
            // suppressed while a dispute is active.
            if (warnedMode && !warned && !disputeActive && tx.getDeliveryDeadline() != null) {
                Instant graceDeadline = autoReleaseThreshold(tx);
                if (now.isBefore(graceDeadline)) {
                    graceMillis = graceDeadline.toEpochMilli();
                    graceText = humanizeUntil(now, graceDeadline);
                }
            }

            // After the warning: the 24-hour auto-completion timer, STANDARD_COURIER
            // only (local-dispatch never auto-completes), suppressed while disputed.
            if (warned && !disputeActive
                    && tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER) {
                Instant autoCompleteAt = tx.getGraceExpiryWarnedAt()
                        .plus(EscrowConstants.AUTO_COMPLETE_WARNING_HOURS, ChronoUnit.HOURS);
                if (now.isBefore(autoCompleteAt)) {
                    autoCompleteMillis = autoCompleteAt.toEpochMilli();
                }
            }
        }

        if (tx.getStatus() == TransactionStatus.DELIVERED && tx.getDeliveredAt() != null) {
            Instant inspectionDeadline = tx.getDeliveredAt()
                    .plus(EscrowConstants.INSPECTION_WINDOW_HOURS, ChronoUnit.HOURS);
            inspectionWindowOpen = now.isBefore(inspectionDeadline);
            if (inspectionWindowOpen) {
                inspectionMillis = inspectionDeadline.toEpochMilli();
                inspectionText = humanizeUntil(now, inspectionDeadline);
            }
        }

        // Derive the single card phase + label from the state computed above.
        // The branch order is safe: graceMillis (pre-warning grace) and
        // autoCompleteMillis (warned courier) are mutually exclusive by
        // construction, and each earlier branch's condition excludes the later ones.
        CountdownPhase phase;
        String cardLabel;
        if (graceMillis != null) {
            phase = CountdownPhase.GRACE;
            cardLabel = "Delivery Grace";
        } else if (autoCompleteMillis != null) {
            phase = CountdownPhase.WARNED_COURIER;
            cardLabel = "Transaction Auto-complete";
        } else if (warned && tx.getStatus() == TransactionStatus.DISPATCHED) {
            // Warned but no auto-completion timer: local-dispatch (never auto-
            // completes) OR a courier whose timer is suppressed by an active
            // dispute. Same "grace ended, funds held" message either way.
            phase = CountdownPhase.WARNED_NO_TIMER;
            cardLabel = "Action needed";
        } else if (inspectionMillis != null) {
            phase = CountdownPhase.INSPECTION;
            cardLabel = "Inspection";
        } else {
            phase = CountdownPhase.NONE;
            cardLabel = null;
        }

        return new CountdownInfo(graceText, graceMillis, inspectionText, inspectionMillis,
                autoCompleteMillis, warned, inspectionWindowOpen, phase, cardLabel);
    }

    /**
     * A coarse human string for the time from now until the deadline — "2 days",
     * "18 hours", "45 minutes", "less than a minute". The template's JavaScript
     * replaces this with a live tick where it runs; this is the no-JavaScript
     * fallback, so it need not be second-accurate.
     */
    private static String humanizeUntil(Instant now, Instant deadline) {
        long minutes = ChronoUnit.MINUTES.between(now, deadline);
        if (minutes < 1) {
            return "less than a minute";
        }
        if (minutes < 60) {
            return minutes + (minutes == 1 ? " minute" : " minutes");
        }
        long hours = minutes / 60;
        if (hours < 24) {
            return hours + (hours == 1 ? " hour" : " hours");
        }
        long days = hours / 24;
        return days + (days == 1 ? " day" : " days");
    }

    /**
     * The post-confirmation inspection-window monitor. Where
     * runInspectionWindowMonitor handles the buyer who never confirms (the
     * DISPATCHED/buyer-silent grace), this handles the buyer who HAS confirmed:
     * once the buyer confirms receipt the deal sits in DELIVERED (inspecting)
     * with the escrow still HELD, and this monitor completes it — releasing the
     * funds — when the inspection window has elapsed with no problem raised.
     *
     * <p>Anchored on deliveredAt (when the buyer confirmed) plus
     * INSPECTION_WINDOW_HOURS (the post-confirmation window). Skips two cases,
     * reusing the exact exclusions the DISPATCHED monitor uses: a transaction
     * with an active dispute (an inspection-window return is raised AS a dispute,
     * so this pauses auto-completion while it is decided), and a transaction with
     * an in-progress dispute-mandated return (escrow must not release while the
     * buyer is shipping an item back). Each completion runs in its own
     * @Transactional boundary via self-injection so one failure doesn't roll back
     * the others.
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 60000)
    public void runPostConfirmationInspectionMonitor() {
        Instant now = Instant.now();

        List<Long> overdueIds = transactionRepository.findByStatus(TransactionStatus.DELIVERED)
                .stream()
                // The inspection window runs from when the buyer confirmed receipt.
                .filter(tx -> tx.getDeliveredAt() != null
                        && now.isAfter(tx.getDeliveredAt()
                        .plus(EscrowConstants.INSPECTION_WINDOW_HOURS, ChronoUnit.HOURS)))
                // Never auto-complete a transaction under dispute — an
                // inspection-window return is raised AS a dispute, so this pauses
                // completion until an admin decides it.
                .filter(tx -> disputeService.activeDisputeForTransaction(tx).isEmpty())
                // Never auto-complete a transaction with an in-progress
                // dispute-mandated return — escrow must stay HELD while the buyer
                // ships the item back (the same exclusion the DISPATCHED monitor uses).
                .filter(tx -> !returnRequestRepository
                        .existsByTransactionAndDisputeIsNotNullAndStatusIn(
                                tx, ReturnService.IN_PROGRESS_RETURN_STATUSES))
                .map(Transaction::getId)
                .toList();

        log.info("Inspection-window monitor: {} DELIVERED transaction(s) past the inspection window",
                overdueIds.size());

        for (Long txId : overdueIds) {
            try {
                self.completeTransaction(txId);
            } catch (Exception e) {
                log.error("Failed to complete inspection-expired transaction {}: {}",
                        txId, e.getMessage(), e);
            }
        }
    }

    /**
     * The instant a dispatched transaction becomes eligible for auto-release:
     * the end of the delivery-deadline day (start of the next day) plus the
     * inspection-window grace, evaluated in WAT so the boundary doesn't slip
     * an hour under a UTC server clock.
     */
    private static Instant autoReleaseThreshold(Transaction tx) {
        return tx.getDeliveryDeadline()
                .plusDays(1)
                .atStartOfDay(WAT)
                .toInstant()
                .plus(EscrowConstants.DELIVERY_GRACE_HOURS, ChronoUnit.HOURS);
    }

    // ── Scheduled payout sweep (Phase 7 Stage 2) ────────────────────────

    /**
     * Initiates Paystack transfers for QUEUED payouts, outside any DB
     * transaction. completeInternal only records a Payout (QUEUED when a
     * recipient exists, PENDING_SELLER_SETUP when not); this sweep is the ONLY
     * place a transfer is initiated - the Paystack HTTP call must not run inside
     * the escrow-release transaction (funding pin). Selects ONLY QUEUED (a
     * PENDING_SELLER_SETUP payout is released to QUEUED by the bank-account
     * confirm handler, not here). Find-IDs-then-work-per-id through the self
     * proxy, exactly like runInspectionWindowMonitor, so one failed payout
     * doesn't roll back the others.
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 90000)
    public void runPayoutSweep() {
        List<Long> queuedIds = payoutRepository.findByStatus(PayoutStatus.QUEUED)
                .stream()
                .map(Payout::getId)
                .toList();

        if (!queuedIds.isEmpty()) {
            log.info("Payout sweep: {} QUEUED payout(s) to initiate", queuedIds.size());
        }

        for (Long payoutId : queuedIds) {
            try {
                self.initiateQueuedPayout(payoutId);
            } catch (com.alarina.exception.PaymentGatewayException e) {
                // Classify on Paystack's error CODE, not the HTTP status (pin).
                // Permanent -> mark FAILED (+ reason + notify); transient -> leave
                // QUEUED for the next tick (the reference is persisted, so a retry
                // re-sends the same one and Paystack dedups).
                if (isPermanentPayoutFailure(e.getGatewayCode())) {
                    String reason = e.getMessage() != null ? e.getMessage() : "Transfer rejected.";
                    self.markPayoutPermanentlyFailed(payoutId, reason, e.getGatewayCode());
                    log.error("Payout {} PERMANENTLY FAILED (code={}): {} - marked FAILED, admins "
                                    + "notified, will not retry.", payoutId, e.getGatewayCode(),
                            e.getMessage());
                } else {
                    // Transient (network/timeout/5xx/429, or no code): stay QUEUED.
                    log.warn("Payout {} transient failure (code={}): {} - staying QUEUED for retry.",
                            payoutId, e.getGatewayCode(), e.getMessage());
                }
            } catch (Exception e) {
                // Non-gateway error (shouldn't normally happen) - leave QUEUED, log loud.
                log.error("Failed to initiate payout {} (non-gateway): {}",
                        payoutId, e.getMessage(), e);
            }
        }
    }

    /**
     * Known-permanent Paystack transfer-initiation error codes, plus the default
     * rule: an UNRECOGNIZED client-error code is ALSO treated as permanent (pin -
     * retrying an unknown client error forever has no exit; marking FAILED puts a
     * human on it via the admin notification). Null code = transient by default
     * (a transport/timeout error, which SHOULD retry). So: a code that is present
     * and not a known-transient one is permanent; absence of a code is transient.
     *
     * <p>Known-transient codes we explicitly keep QUEUED (retry): none are
     * currently enumerated - transient failures (network, timeout, 5xx, 429)
     * arrive as either no code or a 5xx without a business code, so the null-code
     * path covers them. If Paystack ever returns a retryable business code, add
     * it to the transient set here.
     */
    private static boolean isPermanentPayoutFailure(String gatewayCode) {
        if (gatewayCode == null || gatewayCode.isBlank()) {
            // No machine code -> transport/timeout/5xx -> transient -> keep QUEUED.
            return false;
        }
        // A present business code from a 4xx is permanent (transfer_unavailable,
        // invalid_recipient, etc.), and an unrecognized present code defaults to
        // permanent too (no infinite-retry exit for an unknown client error).
        return true;
    }

    /**
     * Initiates one QUEUED payout, in the crash-safe sequence (pin):
     * <ol>
     *   <li>(small tx) generate ALARINA-PAYOUT-{8hex} and PERSIST it on the
     *       Payout row - reference-first, so the row carries it before any HTTP;</li>
     *   <li>(NO tx) POST /transfer with that exact reference;</li>
     *   <li>(small tx) mark the Payout PENDING (awaiting the webhook).</li>
     * </ol>
     * A crash between (2) and (3) is safe: Paystack dedups on the reference, so
     * the next sweep tick re-sends the SAME reference and gets the SAME transfer
     * back rather than paying twice. Re-checks QUEUED under each small tx so a
     * concurrent state change (or a double sweep) can't double-initiate.
     */
    public void initiateQueuedPayout(Long payoutId) {
        // Step 1 (small tx): stamp and persist the reference, re-checking QUEUED.
        String reference = self.stampPayoutReference(payoutId);
        if (reference == null) {
            // Not QUEUED (already advanced, or released elsewhere) - skip.
            return;
        }

        // Re-read the initiation inputs (recipient, amount) for the HTTP call.
        Payout payout = payoutRepository.findById(payoutId)
                .orElseThrow(() -> new EntityValidationException("Payout not found: " + payoutId));
        String recipientCode = payout.getRecipientCode();
        BigDecimal amount = payout.getAmount();
        Long txId = payout.getTransaction().getId();

        // Step 2 (NO tx): the Paystack transfer. A gateway failure here leaves the
        // Payout with its reference persisted but still QUEUED (mark-PENDING never
        // ran) - the next tick retries with the SAME reference (safe dedup). We do
        // NOT mark FAILED on a transient initiate error; only a transfer.failed
        // webhook (or a definitive OTP/failed initiate status) settles it negative.
        PaystackTransferResponse transfer = paystackService.initiateTransfer(
                recipientCode, amount, "Alarina payout for transaction " + txId, reference);

        // Step 3 (small tx): settle the initiate outcome.
        self.applyPayoutInitiation(payoutId, transfer.status());
    }

    /**
     * Step 1 helper (own tx): if the Payout is QUEUED, generate + persist its
     * transfer reference and return it; otherwise return null (skip). Kept tiny
     * and transactional so the reference is durably on the row before the HTTP
     * call.
     */
    @Transactional(rollbackFor = Exception.class)
    public String stampPayoutReference(Long payoutId) {
        Payout payout = payoutRepository.findById(payoutId)
                .orElseThrow(() -> new EntityValidationException("Payout not found: " + payoutId));
        if (payout.getStatus() != PayoutStatus.QUEUED) {
            return null;
        }
        // Reuse an already-stamped reference if a prior tick got this far (so a
        // crash-after-stamp retries the SAME reference, never a new one).
        String reference = payout.getGatewayTransferReference();
        if (reference == null || reference.isBlank()) {
            reference = "ALARINA-PAYOUT-"
                    + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            payout.setGatewayTransferReference(reference);
            payoutRepository.save(payout);
        }
        return reference;
    }

    /**
     * Step 3 helper (own tx): apply the initiate status. A canonical PENDING
     * (transfer accepted, awaiting the webhook) advances the Payout to PENDING.
     * A definitive FAILED at initiate marks it FAILED (retryable). OTP means the
     * transfer is held pending an OTP the integration hasn't supplied - we leave
     * a loud marker and do NOT treat it as sent (register: disable transfer OTP
     * in the test dashboard / handle OTP before production). Only flips from
     * QUEUED, so a webhook that already settled the row wins.
     */
    @Transactional(rollbackFor = Exception.class)
    public void applyPayoutInitiation(Long payoutId, String initiateStatus) {
        Payout payout = payoutRepository.findById(payoutId)
                .orElseThrow(() -> new EntityValidationException("Payout not found: " + payoutId));
        if (payout.getStatus() != PayoutStatus.QUEUED) {
            // A webhook (or another tick) already advanced it - don't clobber.
            log.info("applyPayoutInitiation no-op: payoutId={} already {}",
                    payoutId, payout.getStatus());
            return;
        }
        if ("FAILED".equals(initiateStatus)) {
            payout.setStatus(PayoutStatus.FAILED);
            payout.setFailureReason("Transfer rejected at initiation.");
            payoutRepository.save(payout);
            log.error("Payout FAILED at initiate: payoutId={} txId={}",
                    payoutId, payout.getTransaction().getId());
            return;
        }
        if ("OTP".equals(initiateStatus)) {
            // Held pending OTP - not sent. Leave QUEUED->PENDING deliberately NOT
            // done; mark the reason so it's visible. (Register: disable transfer
            // OTP in test mode; handle OTP flow before production.)
            payout.setFailureReason("Transfer requires OTP approval (not provided). "
                    + "Disable transfer OTP in test mode / handle OTP before production.");
            payoutRepository.save(payout);
            log.error("Payout needs OTP (NOT sent): payoutId={} txId={} - reference={} held at "
                            + "Paystack pending OTP.", payoutId, payout.getTransaction().getId(),
                    payout.getGatewayTransferReference());
            return;
        }
        // PENDING (or SUCCESSFUL if Paystack settled instantly): advance to
        // PENDING and let the webhook confirm. If Paystack ever returns SUCCESSFUL
        // synchronously, the webhook is still the source of truth for paidAt.
        payout.setStatus(PayoutStatus.PENDING);
        payoutRepository.save(payout);
        log.info("Payout initiated (PENDING): payoutId={} txId={} reference={} - awaiting "
                        + "transfer webhook.", payoutId, payout.getTransaction().getId(),
                payout.getGatewayTransferReference());
    }

    /**
     * Marks a payout permanently FAILED after a non-retryable transfer-initiation
     * rejection, stores Paystack's message in failureReason, and notifies all
     * admins (a human must act - the seller is owed money we couldn't send). Own
     * transaction. Only flips from QUEUED (a webhook or another tick that already
     * advanced it wins). FAILED is NOT terminal-closed: it is an unsettled debt
     * that an admin requeues (FAILED -> QUEUED) once the blocker is fixed (e.g.
     * the Paystack account is upgraded to allow transfers).
     */
    @Transactional(rollbackFor = Exception.class)
    public void markPayoutPermanentlyFailed(Long payoutId, String reason, String gatewayCode) {
        Payout payout = payoutRepository.findById(payoutId)
                .orElseThrow(() -> new EntityValidationException("Payout not found: " + payoutId));
        if (payout.getStatus() != PayoutStatus.QUEUED) {
            log.info("markPayoutPermanentlyFailed no-op: payoutId={} already {}",
                    payoutId, payout.getStatus());
            return;
        }
        payout.setStatus(PayoutStatus.FAILED);
        payout.setFailureReason(gatewayCode != null
                ? ("[" + gatewayCode + "] " + reason) : reason);
        payoutRepository.save(payout);

        Transaction tx = payout.getTransaction();
        for (User admin : userRepository.findByRole(com.alarina.model.enums.UserRole.ADMIN)) {
            notificationService.createInAppNotification(admin,
                    "Payout failed - action needed",
                    "The payout for Transaction ID: " + tx.getId() + " (seller "
                            + tx.getSeller().getFullName() + ", amount NGN " + payout.getAmount()
                            + ") could not be sent: " + reason
                            + " The seller is still owed this money - once the cause is resolved, "
                            + "the payout can be retried.");
        }
    }

    /**
     * Settles a payout from a Paystack transfer webhook (transfer.success /
     * transfer.failed / transfer.reversed). The payout-side mirror of
     * confirmPayment, with one important structural difference around REVERSALS.
     *
     * <p>NO AMOUNT CHECK (unlike confirmPayment): confirmPayment distrusts the
     * charge amount because it was set by an external hosted checkout the buyer
     * interacted with. A transfer amount, by contrast, was set BY US at initiate
     * (the snapshotted payout amount) - there is no externally-supplied amount to
     * distrust - so we verify status only.
     *
     * <p>Two entry states are handled, because a transfer can REVERSE AFTER
     * SUCCEEDING (Paystack returns funds to the platform balance days later), so
     * transfer.reversed typically arrives when the payout is already SUCCESSFUL:
     * <ol>
     *   <li>PENDING -> the normal settle flow: row-locked, verify with Paystack
     *       (source of truth), then SUCCESSFUL -> paidAt + notify seller;
     *       FAILED/REVERSED -> FAILED + reason + notify admins; still-pending ->
     *       leave PENDING (the webhook fires again).</li>
     *   <li>SUCCESSFUL -> verify; if Paystack now says REVERSED, the money came
     *       back - flip to FAILED (clear paidAt), notify admins (requeueable
     *       debt). Any other verified status is a no-op (e.g. a duplicate
     *       transfer.success on an already-settled payout).</li>
     * </ol>
     * FAILED -> no-op (terminal until an admin requeues it). The enum is
     * unchanged: FAILED's "money still owed" semantics fit a reversal exactly.
     *
     * <p>Row-locked (PESSIMISTIC_WRITE) so duplicate/retried webhooks serialize
     * and settle exactly once. An unknown reference raises
     * PermanentPaymentException (funnel -> 200 + reconcile); a transient failure
     * propagates (funnel -> 500 redeliver into this idempotent method).
     */
    @Transactional(rollbackFor = Exception.class)
    public void confirmPayout(String reference) {
        Payout payout = payoutRepository.findByGatewayTransferReferenceForUpdate(reference)
                .orElseThrow(() -> new PermanentPaymentException(
                        "No payout for transfer reference: " + reference));

        PayoutStatus current = payout.getStatus();
        Transaction tx = payout.getTransaction();

        if (current == PayoutStatus.PENDING) {
            // Verify with Paystack (source of truth), not the webhook body alone.
            PaystackTransferResponse verified = paystackService.verifyTransfer(reference);
            if ("SUCCESSFUL".equals(verified.status())) {
                payout.setStatus(PayoutStatus.SUCCESSFUL);
                payout.setPaidAt(Instant.now());
                payoutRepository.save(payout);
                log.info("Payout SUCCESSFUL: payoutId={} txId={} reference={} amount={}",
                        payout.getId(), tx.getId(), reference, payout.getAmount());
                notificationService.createInAppAndEmailNotification(tx.getSeller(),
                        "Payout sent",
                        "Your payout of NGN " + payout.getAmount() + " for Transaction ID: "
                                + tx.getId() + " has been sent to your bank account.");
            } else if ("FAILED".equals(verified.status())
                    || "REVERSED".equals(verified.status())) {
                payout.setStatus(PayoutStatus.FAILED);
                payout.setFailureReason("Transfer " + verified.status().toLowerCase()
                        + " (confirmed via Paystack verify after the transfer webhook).");
                payoutRepository.save(payout);
                log.error("Payout FAILED (webhook-confirmed {}): payoutId={} txId={} reference={} "
                                + "- seller still owed, requeueable.", verified.status(),
                        payout.getId(), tx.getId(), reference);
                notifyAdminsPayoutFailed(tx, payout);
            } else {
                // Still pending/otp at Paystack - leave PENDING; the webhook fires again.
                log.info("confirmPayout: reference={} still {} at Paystack - leaving PENDING",
                        reference, verified.status());
            }
            return;
        }

        if (current == PayoutStatus.SUCCESSFUL) {
            // A transfer can reverse AFTER success. transfer.reversed lands here
            // (payout already SUCCESSFUL). Verify: only a REVERSED status undoes
            // it - the money returned to the platform balance and the seller is
            // owed again. Any other status (e.g. a duplicate transfer.success) is
            // a no-op.
            PaystackTransferResponse verified = paystackService.verifyTransfer(reference);
            if ("REVERSED".equals(verified.status())) {
                payout.setStatus(PayoutStatus.FAILED);
                payout.setPaidAt(null);   // it did not, in the end, land
                payout.setFailureReason("Transfer reversed after success - funds returned to "
                        + "platform balance; seller is owed again.");
                payoutRepository.save(payout);
                log.error("Payout REVERSED after success: payoutId={} txId={} reference={} - "
                                + "flipped SUCCESSFUL->FAILED, seller owed again, requeueable.",
                        payout.getId(), tx.getId(), reference);
                notifyAdminsPayoutFailed(tx, payout);
            } else {
                log.info("confirmPayout: reference={} already SUCCESSFUL, verified {} - no-op",
                        reference, verified.status());
            }
            return;
        }

        // FAILED (or any other non-actionable state) - terminal until requeued.
        log.info("confirmPayout no-op: reference={} is {}", reference, current);
    }

    /** Notifies all admins a payout failed (a requeueable debt - seller still owed). */
    private void notifyAdminsPayoutFailed(Transaction tx, Payout payout) {
        for (User admin : userRepository.findByRole(com.alarina.model.enums.UserRole.ADMIN)) {
            notificationService.createInAppNotification(admin,
                    "Payout failed - action needed",
                    "The payout for Transaction ID: " + tx.getId() + " (seller "
                            + tx.getSeller().getFullName() + ", amount NGN " + payout.getAmount()
                            + ") failed at the bank transfer stage. The seller is still owed "
                            + "this money - once the cause is resolved, the payout can be "
                            + "retried.");
        }
    }
}