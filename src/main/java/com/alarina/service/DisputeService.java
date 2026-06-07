package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.CancellationDecision;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.entity.FeeAgreement;
import com.alarina.model.enums.FaultType;
import com.alarina.repository.CancellationRequestRepository;
import com.alarina.repository.FeeAgreementRepository;
import com.alarina.repository.DisputeRepository;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;



/**
 * The terminal-arbitration layer. Handles dispute creation (manual by
 * a party, or auto-triggered when a return escalates), admin review,
 * and resolution with side effects on the EscrowRecord.
 *
 * <p>Resolution semantics:
 * <ul>
 *   <li>FAVOUR_BUYER  — flip escrow to REFUNDED + refundedAt</li>
 *   <li>FAVOUR_SELLER — flip escrow to RELEASED + releasedAt</li>
 *   <li>PARTIAL_REFUND — no automatic escrow change; the admin records
 *       the split amount in resolution notes. Phase 7 will hook real
 *       Paystack split-refund APIs.</li>
 * </ul>
 */
@Service
public class DisputeService {

    private static final Logger log = LoggerFactory.getLogger(DisputeService.class);

    /**
     * Transaction states where a party can raise a manual dispute — only
     * while funds are still held in escrow. Once COMPLETED the escrow has
     * been released and once REFUNDED it has been returned, so a dispute
     * then would have no held funds to act on (resolving it could not move
     * money that has already left escrow). The escalated-return path uses
     * createDisputeForEscalatedReturn, which bypasses this check.
     */
    private static final Set<TransactionStatus> DISPUTABLE_STATUSES = Set.of(
            TransactionStatus.PAID,
            TransactionStatus.DISPATCHED,
            TransactionStatus.DELIVERED
    );

    private final DisputeRepository disputeRepository;
    private final TransactionRepository transactionRepository;
    private final EscrowRecordRepository escrowRecordRepository;
    private final NotificationService notificationService;
    private final FeeAgreementRepository feeAgreementRepository;
    private final CancellationRequestRepository cancellationRequestRepository;

    public DisputeService(DisputeRepository disputeRepository,
                          TransactionRepository transactionRepository,
                          EscrowRecordRepository escrowRecordRepository,
                          NotificationService notificationService,
                          FeeAgreementRepository feeAgreementRepository,
                          CancellationRequestRepository cancellationRequestRepository) {
        this.disputeRepository = disputeRepository;
        this.transactionRepository = transactionRepository;
        this.escrowRecordRepository = escrowRecordRepository;
        this.notificationService = notificationService;
        this.feeAgreementRepository = feeAgreementRepository;
        this.cancellationRequestRepository = cancellationRequestRepository;
    }

    // ── Manual dispute creation (buyer or seller) ───────────────────────

    @Transactional(rollbackFor = Exception.class)
    public Dispute createDispute(Long txId, User raisedBy, String reason) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        boolean isParty = tx.getBuyer().getId().equals(raisedBy.getId())
                || tx.getSeller().getId().equals(raisedBy.getId());
        if (!isParty) {
            throw new AccessDeniedException(
                    "Only the buyer or seller can raise a dispute");
        }
        if (!DISPUTABLE_STATUSES.contains(tx.getStatus())) {
            throw new InvalidStateException(
                    "Cannot dispute a transaction in state: " + tx.getStatus());
        }
        // Block if there's already an open or under-review dispute on this tx
        boolean hasActive = disputeRepository.findByTransaction(tx).stream()
                .anyMatch(d -> d.getStatus() == DisputeStatus.OPEN
                        || d.getStatus() == DisputeStatus.UNDER_REVIEW);
        if (hasActive) {
            throw new InvalidStateException(
                    "Transaction already has an active dispute");
        }
        // Mutually exclusive with a mutual-cancellation request: if one is
        // pending it must be resolved (accepted/declined/withdrawn) before a
        // dispute can be raised. The cancellation side enforces the converse.
        if (cancellationRequestRepository.existsByTransactionAndDecision(
                tx, CancellationDecision.PENDING)) {
            throw new InvalidStateException(
                    "There is a pending cancellation request on this transaction. "
                            + "Resolve it before raising a dispute.");
        }

        Dispute d = new Dispute();
        d.setTransaction(tx);
        d.setRaisedBy(raisedBy);
        d.setReason(reason);
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute raised: disputeId={}, txId={}, raisedById={}",
                saved.getId(), txId, raisedBy.getId());

        // Notify the counterparty
        User counterparty = tx.getBuyer().getId().equals(raisedBy.getId())
                ? tx.getSeller() : tx.getBuyer();
        notificationService.createInAppAndEmailNotification(
                counterparty,
                "Dispute Raised",
                "A dispute has been raised against transaction \""
                        + tx.getItemTitle() + "\" (#" + tx.getId() + "). Reason: "
                        + reason + ". An admin will review.");

        return saved;
    }

    // ── Internal hookup from ReturnService ──────────────────────────────

    /**
     * Called by ReturnService when a return transitions to ESCALATED.
     * Bypasses the disputable-state and active-dispute checks because
     * the return system has already determined that admin intervention
     * is needed.
     */
    @Transactional(rollbackFor = Exception.class)
    public Dispute createDisputeForEscalatedReturn(Long txId, User raisedBy,
                                                   String syntheticReason) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        Dispute d = new Dispute();
        d.setTransaction(tx);
        d.setRaisedBy(raisedBy);
        d.setReason(syntheticReason);
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute auto-created from escalated return: disputeId={}, txId={}",
                saved.getId(), txId);
        return saved;
    }

    // ── Counterparty response ───────────────────────────────────────────

    /**
     * The party who did NOT raise the dispute adds their side, so the admin can
     * judge on both accounts rather than one. Allowed only while the dispute is
     * active (OPEN/UNDER_REVIEW) and ONLY for the counterparty — the raiser's
     * account is already the reason. Deliberately NOT gated by the disputable
     * window: a seller who can't yet raise a dispute (deadline not passed) must
     * still be able to answer a buyer's dispute. May be updated while active.
     */
    @Transactional(rollbackFor = Exception.class)
    public Dispute respondToDispute(Long txId, User responder, String responseText) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        Dispute d = disputeRepository
                .findFirstByTransactionAndStatusInOrderByCreatedAtDesc(
                        tx, Set.of(DisputeStatus.OPEN, DisputeStatus.UNDER_REVIEW))
                .orElseThrow(() -> new InvalidStateException(
                        "There is no active dispute on this transaction to respond to."));

        boolean isParty = tx.getBuyer().getId().equals(responder.getId())
                || tx.getSeller().getId().equals(responder.getId());
        if (!isParty) {
            throw new AccessDeniedException("Only the buyer or seller can respond to a dispute");
        }
        if (d.getRaisedBy().getId().equals(responder.getId())) {
            throw new InvalidStateException(
                    "You raised this dispute, so your account is already on record. "
                            + "Only the other party can respond.");
        }

        d.setResponse(responseText.trim());
        d.setRespondedAt(Instant.now());
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute response recorded: disputeId={}, txId={}, responderId={}",
                saved.getId(), tx.getId(), responder.getId());

        notificationService.createInAppAndEmailNotification(
                d.getRaisedBy(),
                "Dispute Response Added",
                "The other party has responded to your dispute on \"" + tx.getItemTitle()
                        + "\" (#" + tx.getId() + "). An admin will review both sides.");

        return saved;
    }

    // ── Admin: start review ─────────────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public Dispute startReview(Long disputeId, User admin) {
        requireAdmin(admin, "start dispute review");

        Dispute d = loadDispute(disputeId);
        if (d.getStatus() != DisputeStatus.OPEN) {
            throw new InvalidStateException(
                    "Dispute can only start review from OPEN state. Current: "
                            + d.getStatus());
        }

        d.setStatus(DisputeStatus.UNDER_REVIEW);
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute under review: disputeId={}, adminId={}",
                disputeId, admin.getId());

        Transaction tx = d.getTransaction();
        notificationService.createInAppNotification(
                tx.getBuyer(),
                "Dispute Under Review",
                "An admin is now reviewing the dispute on \"" + tx.getItemTitle() + "\".");
        notificationService.createInAppNotification(
                tx.getSeller(),
                "Dispute Under Review",
                "An admin is now reviewing the dispute on \"" + tx.getItemTitle() + "\".");

        return saved;
    }

    // ── Admin: resolve ──────────────────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public Dispute resolve(Long disputeId, User admin, DisputeOutcome outcome,
                           String buyerNote, String sellerNote,
                           BigDecimal partialRefundAmount, FaultType faultType) {
        requireAdmin(admin, "resolve a dispute");

        if (outcome == null || outcome == DisputeOutcome.PENDING) {
            throw new EntityValidationException(
                    "Resolution outcome must be FAVOUR_BUYER, FAVOUR_SELLER, "
                            + "or PARTIAL_REFUND");
        }
        if (outcome == DisputeOutcome.PARTIAL_REFUND && partialRefundAmount == null) {
            throw new EntityValidationException(
                    "Partial refund amount is required for PARTIAL_REFUND outcome");
        }

        Dispute d = loadDispute(disputeId);
        if (d.getStatus() != DisputeStatus.UNDER_REVIEW) {
            throw new InvalidStateException(
                    "Dispute can only be resolved from UNDER_REVIEW state. Current: "
                            + d.getStatus());
        }

        Transaction tx = d.getTransaction();
        Instant now = Instant.now();

        // Releasing escrow to the seller only makes sense once they've actually
        // shipped (DISPATCHED, or DELIVERED). For an unshipped item the right
        // tools are Cancel & refund or Resume — guard so an admin can't pay a
        // seller who never sent anything. (For PICKUP, "marked ready" is the
        // DISPATCHED state, so this covers it too.)
        if (outcome == DisputeOutcome.FAVOUR_SELLER
                && tx.getStatus() != TransactionStatus.DISPATCHED
                && tx.getStatus() != TransactionStatus.DELIVERED) {
            throw new InvalidStateException(
                    "Releasing funds to the seller is only allowed once the item has been "
                            + "dispatched. For an unshipped item, use Cancel & refund or Resume.");
        }

        // Tracks the computed refund amount (only set for FAVOUR_BUYER).
        // Used to enrich resolution notes and notifications.
        BigDecimal computedRefundAmount = null;

        // Apply the financial side-effect on the escrow
        switch (outcome) {
            case FAVOUR_BUYER -> {
                EscrowRecord escrow = escrowRecordRepository
                        .findByTransactionId(tx.getId())
                        .orElseThrow(() -> new IllegalStateException(
                                "No escrow record for transaction " + tx.getId()));
                escrow.setStatus(EscrowStatus.REFUNDED);
                escrow.setRefundedAt(now);
                escrowRecordRepository.save(escrow);

                // Compute conditional refund amount based on fault type.
                // Legacy txs (no FeeAgreement) or unspecified faultType
                // default to full refund (the original Phase 4 behavior).
                BigDecimal heldAmount = escrow.getHeldAmount();
                Optional<FeeAgreement> agreementOpt =
                        feeAgreementRepository.findByTransactionId(tx.getId());
                if (agreementOpt.isPresent() && faultType != null) {
                    FeeAgreement agreement = agreementOpt.get();
                    computedRefundAmount = switch (faultType) {
                        case SELLER_FAULT -> heldAmount;
                        case BUYER_FAULT  -> heldAmount.subtract(agreement.getBuyerFee());
                        case SHARED       -> heldAmount.subtract(agreement.getSellerFee());
                    };
                    log.info("FAVOUR_BUYER conditional refund: faultType={}, heldAmount={}, "
                                    + "computedRefund={}",
                            faultType, heldAmount, computedRefundAmount);
                } else {
                    computedRefundAmount = heldAmount;
                    log.info("FAVOUR_BUYER full refund (no FeeAgreement or faultType): {}",
                            computedRefundAmount);
                }
                log.info("Dispute outcome FAVOUR_BUYER — escrow flipped to REFUNDED: txId={}",
                        tx.getId());

                // The dispute reverses the deal — the transaction is now refunded.
                tx.setStatus(TransactionStatus.REFUNDED);
                transactionRepository.save(tx);
            }
            case FAVOUR_SELLER -> {
                EscrowRecord escrow = escrowRecordRepository
                        .findByTransactionId(tx.getId())
                        .orElseThrow(() -> new IllegalStateException(
                                "No escrow record for transaction " + tx.getId()));
                escrow.setStatus(EscrowStatus.RELEASED);
                escrow.setReleasedAt(now);
                escrowRecordRepository.save(escrow);
                log.info("Dispute outcome FAVOUR_SELLER — escrow flipped to RELEASED: txId={}",
                        tx.getId());

                // Funds released to the seller — the transaction is now complete.
                tx.setStatus(TransactionStatus.COMPLETED);
                tx.setCompletedAt(now);
                transactionRepository.save(tx);
            }
            case PARTIAL_REFUND -> {
                // No automatic escrow change — Paystack split-refund is Phase 7.
                // The transaction lifecycle still concludes here; the held funds
                // are reconciled (part refunded, part released) when the real
                // refund runs. Escrow stays HELD until then.
                tx.setStatus(TransactionStatus.COMPLETED);
                tx.setCompletedAt(now);
                transactionRepository.save(tx);
                log.info("Dispute outcome PARTIAL_REFUND — amount {} recorded for txId={}",
                        partialRefundAmount, tx.getId());
            }
            case CANCEL_REFUND -> {
                // A granted cancellation: the deal is called off and the buyer
                // gets the full held amount back. No fault apportionment — a
                // clean, no-fault cancellation. The transaction is marked
                // CANCELLED (not COMPLETED), so it reads as called-off on both
                // sides. (Buyer-fee refund mechanics settle in Phase 7, like
                // every other refund.)
                EscrowRecord escrow = escrowRecordRepository
                        .findByTransactionId(tx.getId())
                        .orElseThrow(() -> new IllegalStateException(
                                "No escrow record for transaction " + tx.getId()));
                escrow.setStatus(EscrowStatus.REFUNDED);
                escrow.setRefundedAt(now);
                escrowRecordRepository.save(escrow);
                tx.setStatus(TransactionStatus.CANCELLED);
                transactionRepository.save(tx);
                log.info("Dispute outcome CANCEL_REFUND — cancellation granted, escrow "
                        + "REFUNDED, transaction CANCELLED, txId={}", tx.getId());
            }
            case RESUME -> {
                // A denied cancellation: the deal stands. No money moves and the
                // transaction stays PAID, so the seller can proceed to dispatch
                // once the dispute is closed. Escrow remains HELD.
                log.info("Dispute outcome RESUME — cancellation denied, transaction "
                        + "continues at PAID, txId={}", tx.getId());
            }
            default -> throw new EntityValidationException("Invalid outcome: " + outcome);
        }

        // resolutionNotes is the internal record — the computed financial
        // summary. The admin's free-text now lives in the per-party notes below.
        StringBuilder record = new StringBuilder();
        if (outcome == DisputeOutcome.PARTIAL_REFUND) {
            record.append("Partial refund amount: NGN ").append(partialRefundAmount);
        }
        if (outcome == DisputeOutcome.FAVOUR_BUYER && computedRefundAmount != null) {
            if (record.length() > 0) record.append(" | ");
            record.append("Refund amount: NGN ").append(computedRefundAmount);
            if (faultType != null) {
                record.append(" (fault: ").append(faultType.name()).append(")");
            }
        }

        d.setStatus(DisputeStatus.RESOLVED);
        d.setOutcome(outcome);
        d.setResolvedBy(admin);
        d.setResolvedAt(now);
        d.setResolutionNotes(record.length() > 0 ? record.toString() : null);
        d.setBuyerNote(buyerNote != null && !buyerNote.isBlank() ? buyerNote.trim() : null);
        d.setSellerNote(sellerNote != null && !sellerNote.isBlank() ? sellerNote.trim() : null);
        Dispute saved = disputeRepository.save(d);

        // Notify both parties. A shared base line carries the outcome (and the
        // refund amount, for the buyer); each party then receives only their own
        // note, if the admin left one.
        String base = "The dispute on \"" + tx.getItemTitle()
                + "\" has been resolved: " + outcomeLabel(outcome) + ".";
        String buyerBody = base;
        if (computedRefundAmount != null && outcome == DisputeOutcome.FAVOUR_BUYER) {
            buyerBody += " Refund amount: NGN " + computedRefundAmount + ".";
        }
        if (d.getBuyerNote() != null) {
            buyerBody += " Note from the admin: " + d.getBuyerNote();
        }
        String sellerBody = base;
        if (d.getSellerNote() != null) {
            sellerBody += " Note from the admin: " + d.getSellerNote();
        }
        notificationService.createInAppAndEmailNotification(tx.getBuyer(),
                "Dispute Resolved", buyerBody);
        notificationService.createInAppAndEmailNotification(tx.getSeller(),
                "Dispute Resolved", sellerBody);

        return saved;
    }

    // ── Admin: close ────────────────────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public Dispute close(Long disputeId, User admin) {
        requireAdmin(admin, "close a dispute");

        Dispute d = loadDispute(disputeId);
        if (d.getStatus() != DisputeStatus.RESOLVED) {
            throw new InvalidStateException(
                    "Dispute can only be closed from RESOLVED state. Current: "
                            + d.getStatus());
        }

        d.setStatus(DisputeStatus.CLOSED);
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute closed: disputeId={}, adminId={}", disputeId, admin.getId());
        return saved;
    }

    // ── Auto-resolution on buyer confirmation ───────────────────────────

    /**
     * Closes a seller-raised dispute when the buyer confirms receipt: the
     * confirmation IS the resolution, in the seller's favour. Called from
     * EscrowEngineService.confirmReceipt — no admin, and no escrow change
     * here (confirmReceipt releases the escrow). resolvedBy stays null to
     * mark a system resolution.
     */
    @Transactional(rollbackFor = Exception.class)
    public void resolveOnBuyerConfirmation(Dispute dispute) {
        if (dispute.getStatus() != DisputeStatus.OPEN
                && dispute.getStatus() != DisputeStatus.UNDER_REVIEW) {
            return; // not active — nothing to close
        }
        dispute.setStatus(DisputeStatus.RESOLVED);
        dispute.setOutcome(DisputeOutcome.FAVOUR_SELLER);
        dispute.setResolvedAt(Instant.now());
        dispute.setResolutionNotes(
                "Buyer confirmed receipt — dispute closed in the seller's favour.");
        disputeRepository.save(dispute);

        Transaction tx = dispute.getTransaction();
        log.info("Dispute auto-resolved on buyer confirmation: disputeId={}, txId={}",
                dispute.getId(), tx.getId());

        String body = "The dispute on \"" + tx.getItemTitle() + "\" (#" + tx.getId()
                + ") was closed because the buyer confirmed receipt. Funds have been "
                + "released to the seller.";
        notificationService.createInAppAndEmailNotification(tx.getBuyer(),
                "Dispute Resolved", body);
        notificationService.createInAppAndEmailNotification(tx.getSeller(),
                "Dispute Resolved", body);
    }

    // ── Read access ────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Dispute fetchForViewer(Long disputeId, User viewer) {
        Dispute d = loadDispute(disputeId);
        Transaction tx = d.getTransaction();
        boolean isParty = tx.getBuyer().getId().equals(viewer.getId()) || tx.getSeller().getId().equals(viewer.getId());
        boolean isAdmin = viewer.getRole() != null && viewer.getRole().name().equals("ADMIN");
        if (!isParty && !isAdmin) {
            throw new AccessDeniedException(
                    "You don't have access to this dispute");
        }
        return d;
    }

    /**
     * The most recent dispute on a transaction, or empty. Powers the
     * dispute card on the buyer/seller transaction-detail page and the
     * decision to suppress confirm-receipt while a dispute is active.
     * Eagerly loaded via the repository @EntityGraph, so the caller may
     * read the dispute's associations after this method returns.
     */
    @Transactional(readOnly = true)
    public Optional<Dispute> latestDisputeForTransaction(Transaction tx) {
        return disputeRepository.findFirstByTransactionOrderByCreatedAtDesc(tx);
    }

    /**
     * The active (OPEN or UNDER_REVIEW) dispute on a transaction, if any.
     */
    @Transactional(readOnly = true)
    public Optional<Dispute> activeDisputeForTransaction(Transaction tx) {
        return disputeRepository.findFirstByTransactionAndStatusInOrderByCreatedAtDesc(
                tx, Set.of(DisputeStatus.OPEN, DisputeStatus.UNDER_REVIEW));
    }

    /**
     * Every dispute, newest first, for the admin queue — transaction, parties,
     * raiser and resolver eagerly loaded so the queue and detail pages render
     * under open-in-view=false. The controller splits these into the active
     * (OPEN/UNDER_REVIEW) and settled (RESOLVED/CLOSED) groups.
     */
    @Transactional(readOnly = true)
    public List<Dispute> listAllForAdmin() {
        return disputeRepository.findAllByOrderByCreatedAtDesc();
    }

    // ── Helpers ─────────────────────────────────────────────────────────

    /** A reader-friendly phrase for the outcome, used in resolution notices. */
    private static String outcomeLabel(DisputeOutcome outcome) {
        return switch (outcome) {
            case FAVOUR_BUYER -> "in the buyer's favour";
            case FAVOUR_SELLER -> "in the seller's favour";
            case PARTIAL_REFUND -> "a partial refund";
            case CANCEL_REFUND -> "cancelled, with a full refund to the buyer";
            case RESUME -> "the transaction will continue";
            case PENDING -> "pending";
        };
    }

    private Dispute loadDispute(Long disputeId) {
        return disputeRepository.findById(disputeId)
                .orElseThrow(() -> new EntityValidationException(
                        "Dispute not found: " + disputeId));
    }

    private void requireAdmin(User user, String action) {
        if (user.getRole() == null || !user.getRole().name().equals("ADMIN")) {
            throw new AccessDeniedException(
                    "Only admins can " + action);
        }
    }
}