package com.alarina.service;

import com.alarina.config.EscrowConstants;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Payment;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.FeePayer;
import com.alarina.model.enums.PaymentStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.PaymentRepository;
import com.alarina.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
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
 * in a read step and then calls completeTransaction once per ID through
 * a self-injected proxy, so one failure can't cascade-fail the rest.
 */
@Service
public class EscrowEngineService {

    private static final Logger log = LoggerFactory.getLogger(EscrowEngineService.class);

    private final TransactionRepository transactionRepository;
    private final EscrowRecordRepository escrowRecordRepository;
    private final PaymentRepository paymentRepository;
    private final TransactionFeeService transactionFeeService;
    private final NotificationService notificationService;
    private final ManualDeliveryService manualDeliveryService;
    private final FeeAgreementService feeAgreementService;
    private final DisputeService disputeService;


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
                               @Lazy EscrowEngineService self) {
        this.transactionRepository = transactionRepository;
        this.escrowRecordRepository = escrowRecordRepository;
        this.paymentRepository = paymentRepository;
        this.transactionFeeService = transactionFeeService;
        this.notificationService = notificationService;
        this.manualDeliveryService = manualDeliveryService;
        this.feeAgreementService = feeAgreementService;
        this.disputeService = disputeService;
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
                        + "\" (#" + tx.getId() + "). You can now dispatch the item.");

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

        // For LOCAL_DISPATCH, record the carrier and issue a delivery code
        String deliveryCodeToNotify = null;

        if (tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH) {
            manualDeliveryService.createDelivery(tx, details);
            DeliveryConfirmation confirmation = manualDeliveryService.createConfirmation(tx);
            deliveryCodeToNotify = confirmation.getDeliveryCode();
        }

        tx.setStatus(TransactionStatus.DISPATCHED);
        tx.setDispatchedAt(Instant.now());
        Transaction saved = transactionRepository.save(tx);

        log.info("Transaction dispatched: txId={}, mode={}", txId, tx.getDeliveryMode());

        String dispatchedBody = "The seller dispatched \"" + tx.getItemTitle()
                + "\" (#" + tx.getId() + "). Expect delivery soon. "
                + "You'll have " + EscrowConstants.INSPECTION_WINDOW_HOURS
                + " hours after receipt to confirm or raise a dispute.";
        if (tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER
                && tx.getTrackingNumber() != null) {
            dispatchedBody += " Track it with "
                    + (tx.getCourierName() != null ? tx.getCourierName() + ", " : "")
                    + "tracking number " + tx.getTrackingNumber() + ".";
        }
        // LOCAL_DISPATCH: fold the delivery code into the dispatch message so the buyer
        // receives it by email too — the parallel of the courier tracking number above.
        if (deliveryCodeToNotify != null) {
            dispatchedBody += " Your delivery code is " + deliveryCodeToNotify
                    + " — reveal it to the dispatch rider ONLY after you have physically "
                    + "received the item.";
        }
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(), "Item Dispatched", dispatchedBody);

        if (deliveryCodeToNotify != null) {
            notificationService.createInAppAndEmailNotification(
                    tx.getBuyer(),
                    "Delivery Code Issued",
                    "Your delivery code for \"" + tx.getItemTitle() + "\" (#" + tx.getId()
                            + ") is: " + deliveryCodeToNotify
                            + ". Reveal this code to the dispatch rider ONLY when you have "
                            + "physically received the item.");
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
    public Transaction confirmReceipt(Long txId, User buyer, String deliveryCode) {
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

        // A dispute pauses the buyer's confirmation only if the BUYER raised it.
        // A SELLER-raised dispute is the seller complaining the buyer won't
        // confirm — so confirming here is exactly the resolution (in the
        // seller's favour); we close it once the transaction completes.
        Dispute sellerDisputeToClose = null;
        java.util.Optional<Dispute> activeDispute =
                disputeService.activeDisputeForTransaction(tx);
        if (activeDispute.isPresent()) {
            Dispute d = activeDispute.get();
            if (d.getRaisedBy().getId().equals(buyer.getId())) {
                throw new InvalidStateException(
                        "You raised a dispute on this transaction; an admin will resolve it. "
                                + "You can't confirm receipt while your own dispute is open.");
            }
            sellerDisputeToClose = d;
        }

        // For LOCAL_DISPATCH, the code is required and must match
        if (tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH) {
            if (deliveryCode == null || deliveryCode.isBlank()) {
                throw new EntityValidationException(
                        "Delivery code is required to confirm receipt of "
                                + "a LOCAL_DISPATCH transaction");
            }
            manualDeliveryService.verifyCode(txId, deliveryCode);
            manualDeliveryService.markDeliveryCompleted(txId);
        }

        Instant now = Instant.now();
        tx.setStatus(TransactionStatus.DELIVERED);
        tx.setDeliveredAt(now);
        transactionRepository.save(tx);

        // Buyer explicitly confirmed — skip the inspection window
        Transaction completed = completeInternal(tx);

        // A seller-raised dispute is resolved by the confirmation itself.
        if (sellerDisputeToClose != null) {
            disputeService.resolveOnBuyerConfirmation(sellerDisputeToClose);
        }
        return completed;
    }

    // ── Final transition: DELIVERED → COMPLETED ─────────────────────────

    /**
     * Public completion method, called by the scheduled monitor after
     * the inspection window expires. Re-fetches the transaction to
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
                .map(agreement -> "Funds for \"" + tx.getItemTitle() + "\" (#" + tx.getId()
                        + ") have been released. Net amount after fee deduction: NGN "
                        + agreement.getSellerNetAmount() + " (platform fee: NGN "
                        + agreement.getSellerFee() + ").")
                .orElseGet(() -> "Funds for \"" + tx.getItemTitle() + "\" (#" + tx.getId()
                        + ") have been released to you.");
        notificationService.createInAppAndEmailNotification(tx.getSeller(),
                "Payment Released", sellerBody);
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Transaction Complete",
                "Transaction \"" + tx.getItemTitle()
                        + "\" (#" + tx.getId() + ") is now complete. Thanks for using Alarina!");

        return saved;
    }

    // ── Scheduled inspection-window monitor ─────────────────────────────

    /**
     * Runs every {@link EscrowConstants#MONITOR_INTERVAL_MS}. Finds
     * DELIVERED transactions whose buyer inspection window has elapsed
     * and completes them. Each completion runs in its own @Transactional
     * boundary (via self-injection) so one failure doesn't roll back
     * the others.
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 60000)
    public void runInspectionWindowMonitor() {
        Instant deadline = Instant.now()
                .minus(EscrowConstants.INSPECTION_WINDOW_HOURS, ChronoUnit.HOURS);

        List<Long> overdueIds = transactionRepository.findByStatus(TransactionStatus.DELIVERED)
                .stream()
                .filter(tx -> tx.getDeliveredAt() != null
                        && tx.getDeliveredAt().isBefore(deadline))
                .map(Transaction::getId)
                .toList();

        log.info("Inspection window monitor: {} overdue transaction(s) to complete",
                overdueIds.size());

        for (Long txId : overdueIds) {
            try {
                self.completeTransaction(txId);
            } catch (Exception e) {
                log.error("Failed to auto-complete transaction {}: {}",
                        txId, e.getMessage(), e);
            }
        }
    }
}