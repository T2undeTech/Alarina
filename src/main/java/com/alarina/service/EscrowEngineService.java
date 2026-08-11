package com.alarina.service;

import com.alarina.config.EscrowConstants;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Payment;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.FeePayer;
import com.alarina.model.enums.PaymentStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.PaymentRepository;
import com.alarina.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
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
    private final TransactionFeeService transactionFeeService;
    private final NotificationService notificationService;
    private final ManualDeliveryService manualDeliveryService;
    private final FeeAgreementService feeAgreementService;
    private final DisputeService disputeService;
    private final CancellationService cancellationService;


    /**
     * Self-injection (via @Lazy to avoid circular construction) lets the
     * scheduled monitor invoke completeTransaction through Spring's
     * proxy, giving each completion its own @Transactional boundary.
     */
    private final EscrowEngineService self;

    public EscrowEngineService(TransactionRepository transactionRepository,
                               EscrowRecordRepository escrowRecordRepository,
                               PaymentRepository paymentRepository,
                               TransactionFeeService transactionFeeService,
                               NotificationService notificationService,
                               ManualDeliveryService manualDeliveryService,
                               FeeAgreementService feeAgreementService,
                               DisputeService disputeService,
                               CancellationService cancellationService,
                               @Lazy EscrowEngineService self) {
        this.transactionRepository = transactionRepository;
        this.escrowRecordRepository = escrowRecordRepository;
        this.paymentRepository = paymentRepository;
        this.transactionFeeService = transactionFeeService;
        this.notificationService = notificationService;
        this.manualDeliveryService = manualDeliveryService;
        this.feeAgreementService = feeAgreementService;
        this.disputeService = disputeService;
        this.cancellationService = cancellationService;
        this.self = self;
    }

    // ── Buyer funds escrow: ACCEPTED → PAID ─────────────────────────────

    /**
     * Buyer confirms payment, escrow becomes HELD. In Phase 4 this is
     * called directly via the API; in Phase 7, the Paystack webhook
     * will invoke this method after verifying the gateway charge.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction fundEscrow(Long txId, User buyer) {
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
        // LOCAL_DISPATCH: the buyer must consent before funding — gated in the UI
        // (disabled Fund button) and enforced here.
        if (tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH
                && !tx.isBuyerDispatchConsented()) {
            throw new InvalidStateException(
                    "You must consent to Local Dispatch before funding this transaction.");
        }

        Instant now = Instant.now();
        BigDecimal buyerFee = transactionFeeService.calculateBuyerFee(tx.getAgreedAmount());
        BigDecimal buyerTotalPayment = tx.getAgreedAmount().add(buyerFee);

        // Record the payment (simulated — Phase 7 will wire a real Paystack reference)
        Payment payment = new Payment();
        payment.setTransaction(tx);
        payment.setGatewayReference("SIM-" + UUID.randomUUID());
        payment.setAmount(buyerTotalPayment);
        payment.setStatus(PaymentStatus.SUCCESSFUL);
        payment.setPaidAt(now);
        Payment savedPayment = paymentRepository.save(payment);

        // Create the escrow record (HELD, with the seller's owed portion)
        EscrowRecord escrow = new EscrowRecord();
        escrow.setTransaction(tx);
        escrow.setHeldAmount(tx.getAgreedAmount());
        escrow.setStatus(EscrowStatus.HELD);
        escrow.setHeldAt(now);
        EscrowRecord savedEscrow = escrowRecordRepository.save(escrow);

        // Advance the transaction state
        tx.setStatus(TransactionStatus.PAID);
        tx.setPaidAt(now);
        Transaction saved = transactionRepository.save(tx);

        log.info("Escrow funded: txId={}, paymentId={}, escrowId={}, buyerPaid={}",
                txId, savedPayment.getId(), savedEscrow.getId(), buyerTotalPayment);

        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Payment Received",
                "The buyer funded escrow for \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + "). You can now dispatch the item.");

        return saved;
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
            tx.setTrackingNumber(trackingNumber.trim());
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
            dispatchedBody += " Once it arrives, confirm receipt to release the funds. "
                    + "If you do not confirm within " + EscrowConstants.INSPECTION_WINDOW_HOURS
                    + " hours after the delivery deadline, the funds are released to the "
                    + "seller automatically.";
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
     * Buyer confirms they received the item. We transition to DELIVERED
     * and then immediately complete — the buyer's confirmation IS the
     * inspection result. The scheduled monitor handles the case where
     * the buyer simply never confirms.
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
        transactionRepository.save(tx);

        // Buyer explicitly confirmed — skip the inspection window
        Transaction completed = completeInternal(tx);

        // A seller-raised or on-hold dispute is resolved by the confirmation itself.
        if (disputeToClose != null) {
            disputeService.resolveOnBuyerConfirmation(disputeToClose);
        }
        return completed;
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

        // Record the two fee rows (both paid, since this is the happy path)
        BigDecimal buyerFee = transactionFeeService.calculateBuyerFee(tx.getAgreedAmount());
        BigDecimal sellerFee = transactionFeeService.calculateSellerFee(tx.getAgreedAmount());
        transactionFeeService.recordFee(tx, FeePayer.BUYER, buyerFee, true);
        transactionFeeService.recordFee(tx, FeePayer.SELLER, sellerFee, true);

        // Advance the transaction state
        tx.setStatus(TransactionStatus.COMPLETED);
        tx.setCompletedAt(now);
        Transaction saved = transactionRepository.save(tx);

        log.info("Transaction completed: txId={}, escrowReleased=true, fees=[buyer={}, seller={}]",
                tx.getId(), buyerFee, sellerFee);

// Enrich the seller's payment-released notification with the net
        // amount (after fee deduction) if a FeeAgreement exists. Legacy
        // transactions (pre-Addendum-1) have no agreement row — fall back
        // to the generic message in that case.
        String sellerBody = feeAgreementService.findForTransactionId(tx.getId())
                .map(agreement -> "Funds for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                        + ") have been released. Net amount after fee deduction: NGN "
                        + agreement.getSellerNetAmount() + " (platform fee: NGN "
                        + agreement.getSellerFee() + ").")
                .orElseGet(() -> "Funds for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                        + ") have been released to you.");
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

        List<Long> overdueIds = transactionRepository.findByStatus(TransactionStatus.DISPATCHED)
                .stream()
                // Auto-release applies only to STANDARD_COURIER — courier tracking
                // is external proof of delivery. LOCAL_DISPATCH (delivery code) and
                // PICKUP (no proof at all) are handled by escalation, not here.
                .filter(tx -> tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER)
                .filter(tx -> tx.getDeliveryDeadline() != null
                        && now.isAfter(autoReleaseThreshold(tx)))
                // Never auto-release a transaction under dispute — those resolve by
                // buyer confirmation or admin decision.
                .filter(tx -> disputeService.activeDisputeForTransaction(tx).isEmpty())
                .map(Transaction::getId)
                .toList();

        log.info("Auto-release monitor: {} STANDARD_COURIER transaction(s) past the grace window",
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
                .plus(EscrowConstants.INSPECTION_WINDOW_HOURS, ChronoUnit.HOURS);
    }
}