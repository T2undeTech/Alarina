package com.alarina.service;

import com.alarina.config.EscrowConstants;
import com.alarina.controller.dto.ReturnAcceptRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.ReturnLogistics;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.*;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.ReturnLogisticsRepository;
import com.alarina.repository.ReturnRequestRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The return-flow state machine. Owns the full reverse-logistics
 * lifecycle: REQUESTED → ACCEPTED → IN_TRANSIT → COMPLETED, with
 * REJECTED and ESCALATED as terminal off-ramps.
 *
 * <p>On COMPLETED, the EscrowRecord that was RELEASED in the forward
 * flow is flipped to REFUNDED with refundedAt set. Actual money
 * movement (Paystack refund call) is Phase 7 — this service records
 * the platform's intent to refund; the webhook flow will execute it.
 *
 * <p>Negotiation rounds: either party can call proposeCost while the
 * return is REQUESTED. After {@link EscrowConstants#MAX_NEGOTIATION_ROUNDS}
 * proposals, the request auto-escalates so an admin can break the
 * deadlock. The scheduled monitor handles the case where the seller
 * simply never responds at all.
 */
@Service
public class ReturnService {

    private static final Logger log = LoggerFactory.getLogger(ReturnService.class);

    /**
     * The "in progress" return statuses — a return occupying one of these is
     * mid-flight (not yet COMPLETED or REJECTED). Single source of truth shared
     * by the stale-mandated-return monitor and the dashboard "Awaiting return"
     * overlay (obs 2/3), so the two can't drift. NOTE: deliberately distinct
     * from raiseReturnRequest's re-raise blocking set, which also includes
     * COMPLETED (you can't re-raise after a completed return) — that set answers
     * a different question and is correctly left separate.
     */
    public static final List<ReturnStatus> IN_PROGRESS_RETURN_STATUSES = List.of(
            ReturnStatus.REQUESTED,
            ReturnStatus.ACCEPTED,
            ReturnStatus.IN_TRANSIT);

    /** Clock zone for hold-until display in notification copy (Stage 2c). */
    private static final java.time.ZoneId WAT = java.time.ZoneId.of("Africa/Lagos");
    private static final java.time.format.DateTimeFormatter HOLD_FMT =
            java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm")
                    .withZone(WAT);

    /**
     * Default delivery-hold horizon when an admin imposes a hold without naming
     * an explicit until-date (Stage 2c). now + RETURN_HOLD_DEFAULT_HOURS. Unlike
     * DisputeService.defaultDeferralUntil, this does NOT anchor to a delivery
     * deadline: the forward delivery deadline is the wrong leg (it bounds the
     * outbound shipment, not the return), and there is no return-delivery-deadline
     * field to anchor to. A flat horizon is the honest default — the admin sets a
     * specific date when they have courier ETA information.
     */
    private Instant defaultReturnHoldUntil() {
        return Instant.now().plus(
                EscrowConstants.RETURN_HOLD_DEFAULT_HOURS, ChronoUnit.HOURS);
    }

    private final ReturnRequestRepository returnRequestRepository;
    private final ReturnLogisticsRepository returnLogisticsRepository;
    private final TransactionRepository transactionRepository;
    private final EscrowRecordRepository escrowRecordRepository;
    private final NotificationService notificationService;
    private final DisputeService disputeService;
    private final UserRepository userRepository;
    private final com.alarina.repository.EvidenceFileRepository evidenceFileRepository;
    private final AuditService auditService;
    private final RefundService refundService;
    private final TrackingNumberService trackingNumberService;
    private final ReturnService self;

    /**
     * Stage 2c hardening — the seller's accept-or-contest response window for a
     * never-accepted report, read from the SAME config key the dispute
     * response-gate reads (DisputeService.responseWindowHours →
     * alarina.dispute.response-window-hours). Same concept (a contested-matter
     * response window) → same source → they move together by construction.
     * Deliberately NOT EscrowConstants.RETURN_CURE_WINDOW_HOURS: the cure clocks
     * and this response window are distinct concepts that happen to share a value
     * today and must be free to diverge.
     */
    @org.springframework.beans.factory.annotation.Value("${alarina.dispute.response-window-hours:48}")
    private long responseWindowHours;

    public ReturnService(ReturnRequestRepository returnRequestRepository,
                         ReturnLogisticsRepository returnLogisticsRepository,
                         TransactionRepository transactionRepository,
                         EscrowRecordRepository escrowRecordRepository,
                         NotificationService notificationService,
                         DisputeService disputeService,
                         UserRepository userRepository,
                         com.alarina.repository.EvidenceFileRepository evidenceFileRepository,
                         AuditService auditService,
                         RefundService refundService,
                         TrackingNumberService trackingNumberService,
                         @Lazy ReturnService self) {
        this.returnRequestRepository = returnRequestRepository;
        this.returnLogisticsRepository = returnLogisticsRepository;
        this.transactionRepository = transactionRepository;
        this.escrowRecordRepository = escrowRecordRepository;
        this.notificationService = notificationService;
        this.disputeService = disputeService;
        this.userRepository = userRepository;
        this.evidenceFileRepository = evidenceFileRepository;
        this.auditService = auditService;
        this.refundService = refundService;
        this.trackingNumberService = trackingNumberService;
        this.self = self;
    }

    // ── Buyer raises a return ───────────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest raiseReturnRequest(Long txId, User buyer, String reason) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException("Only the buyer can raise a return");
        }
        if (tx.getStatus() != TransactionStatus.COMPLETED) {
            throw new InvalidStateException(
                    "Return can only be raised on a COMPLETED transaction. Current: "
                            + tx.getStatus());
        }

        // Block if any return on this tx is currently active or already completed
        List<ReturnRequest> existing = returnRequestRepository.findByTransaction(tx);
        boolean hasBlocking = existing.stream().anyMatch(r ->
                r.getStatus() == ReturnStatus.REQUESTED
                        || r.getStatus() == ReturnStatus.ACCEPTED
                        || r.getStatus() == ReturnStatus.IN_TRANSIT
                        || r.getStatus() == ReturnStatus.COMPLETED);
        if (hasBlocking) {
            throw new InvalidStateException(
                    "Transaction already has an active or completed return — "
                            + "raise a dispute via the support channel instead.");
        }

        ReturnRequest rr = new ReturnRequest();
        rr.setTransaction(tx);
        rr.setReason(reason);
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Return raised: returnId={}, txId={}, buyerId={}",
                saved.getId(), txId, buyer.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Return Requested",
                "The buyer raised a return for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                        + "). Reason: " + reason + ". Please respond within "
                        + EscrowConstants.SELLER_DEADLINE_HOURS + " hours.");

        return saved;
    }

    // ── Cost negotiation (either party) ─────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest proposeCost(Long returnId, User actor,
                                     BigDecimal cost, String message) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        boolean isBuyer = tx.getBuyer().getId().equals(actor.getId());
        boolean isSeller = tx.getSeller().getId().equals(actor.getId());
        if (!isBuyer && !isSeller) {
            throw new AccessDeniedException(
                    "Only the buyer or seller can propose return cost");
        }
        if (rr.getDispute() != null) {
            throw new InvalidStateException(
                    "This return was mandated by a resolved dispute — there is no cost to "
                            + "negotiate. The seller provides the return address and confirms receipt.");
        }
        if (rr.getStatus() != ReturnStatus.REQUESTED) {
            throw new InvalidStateException(
                    "Cost can only be proposed while the return is in REQUESTED state. Current: "
                            + rr.getStatus());
        }

        rr.setNegotiationRounds(rr.getNegotiationRounds() + 1);

        if (rr.getNegotiationRounds() >= EscrowConstants.MAX_NEGOTIATION_ROUNDS) {
            // Hit the round cap — auto-escalate
            rr.setStatus(ReturnStatus.ESCALATED);
            rr.setRespondedAt(Instant.now());
            ReturnRequest saved = returnRequestRepository.save(rr);
            log.info("Return auto-escalated at round cap: returnId={}, rounds={}",
                    returnId, rr.getNegotiationRounds());
            disputeService.createDisputeForEscalatedReturn(
                    tx.getId(), actor,
                    "Return cost negotiation reached "
                            + EscrowConstants.MAX_NEGOTIATION_ROUNDS
                            + " rounds without agreement (Return ID: " + returnId + ").");
            notifyEscalation(tx, "negotiation reached "
                    + EscrowConstants.MAX_NEGOTIATION_ROUNDS + " rounds without agreement");
            return saved;
        }

        ReturnRequest saved = returnRequestRepository.save(rr);

        // Notify the OTHER party of the proposal
        User counterparty = isBuyer ? tx.getSeller() : tx.getBuyer();
        StringBuilder body = new StringBuilder();
        body.append("The ").append(isBuyer ? "buyer" : "seller")
                .append(" proposed NGN ").append(cost)
                .append(" for the return of \"").append(tx.getItemTitle()).append("\".");
        if (message != null && !message.isBlank()) {
            body.append(" Note: ").append(message).append(".");
        }
        body.append(" This is round ").append(rr.getNegotiationRounds())
                .append(" of ").append(EscrowConstants.MAX_NEGOTIATION_ROUNDS).append(".");
        notificationService.createInAppNotification(counterparty,
                "Return Cost Proposal", body.toString());

        return saved;
    }

    // ── Seller accepts ──────────────────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest acceptReturn(Long returnId, User seller,
                                      String returnAddress, String contactPhone,
                                      ReturnShippingMethod shippingMethod) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can accept a return");
        }
        if (rr.getStatus() != ReturnStatus.REQUESTED) {
            throw new InvalidStateException(
                    "Return can only be accepted from REQUESTED state. Current: "
                            + rr.getStatus());
        }
        if (returnAddress == null || returnAddress.isBlank()) {
            throw new EntityValidationException(
                    "A return address is required to accept a return");
        }
        if (contactPhone == null || contactPhone.isBlank()) {
            throw new EntityValidationException(
                    "A contact phone is required to accept a return");
        }
        if (shippingMethod == null) {
            throw new EntityValidationException(
                    "A preferred shipping method is required to accept a return");
        }

        // The buyer is the shipper in the return direction, so the seller's
        // contribution at accept is the destination + how to send it. Address,
        // contact phone, and method are stored as separate typed fields (4.3
        // promoted them out of the old composite string). The logistics record
        // is created at ship-time, when the buyer engages the carrier.
        rr.setReturnAddress(returnAddress.trim());
        rr.setReturnContactPhone(contactPhone.trim());
        rr.setShippingMethod(shippingMethod);
        rr.setStatus(ReturnStatus.ACCEPTED);
        rr.setRespondedAt(Instant.now());
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Return accepted: returnId={}, txId={}", returnId, tx.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Return Accepted",
                "The seller accepted your return for \"" + tx.getItemTitle()
                        + "\" and provided their return address. Ship the item back, then "
                        + "mark it shipped to continue.");

        return saved;
    }

    // ── Return-fee handshake (Section 4.3) ──────────────────────────────
    // Out-of-band settlement of the return shipping fee: the parties agree a
    // figure, the seller transfers it to the buyer directly, the seller records
    // it sent, and the buyer confirms receipt — which is the gate that unlocks
    // markShipped. All three steps require the return to be ACCEPTED (address
    // given, not yet shipped) and require the seller to actually owe a fee.

    /**
     * Responsibility transfer (alternative flow) — the SELLER asks the buyer to
     * cover the return shipping fee. One-shot: one request per return, and the
     * buyer's answer is final. Requires feeSentAt == null (once money has
     * moved, transferring responsibility is incoherent) and an ACCEPTED,
     * fee-owed mandated return. Records only the request; the buyer's explicit
     * accept (respondBuyerFeeCover) is what dissolves the fee machinery.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest requestBuyerFeeCover(Long returnId, User seller) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();
        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException(
                    "Only the seller can request that the buyer cover the return fee");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return has a fee to transfer responsibility for.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "The request can only be made while the return is ACCEPTED. Current: "
                            + rr.getStatus());
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee to transfer.");
        }
        if (rr.getFeeSentAt() != null) {
            throw new InvalidStateException(
                    "The fee has already been marked sent — responsibility can no longer be "
                            + "transferred.");
        }
        if (rr.getBuyerFeeCoverRequestedAt() != null) {
            throw new InvalidStateException(
                    "You have already asked the buyer to cover the fee — their answer is final.");
        }

        rr.setBuyerFeeCoverRequestedAt(Instant.now());
        // Fee never-sent clock: the cover request puts the answer with the
        // buyer — pause (no-op if the clock wasn't running, e.g. a request
        // made from buyer-court with no live proposal).
        pauseFeeStallClock(rr);
        ReturnRequest saved = returnRequestRepository.save(rr);
        log.info("Seller requested buyer fee cover: returnId={}, txId={}", returnId, tx.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Request — Cover the Return Shipping Fee",
                "The seller has asked you to cover the return shipping fee for \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + ") instead of "
                        + "them. If you accept, you ship the item back at your own cost and can ship "
                        + "immediately. If you decline, the seller remains responsible for the fee "
                        + "as normal. Your answer is final.");
        return saved;
    }

    /**
     * Responsibility transfer — the BUYER answers the seller's request. Accept:
     * the fee machinery dissolves through sellerOwesReturnFee (ship form unlocks
     * immediately; any pending proposal is cleared as moot). Decline: the
     * default seller-pays flow resumes. Either answer is final (write-once).
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest respondBuyerFeeCover(Long returnId, User buyer, boolean accept) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();
        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException(
                    "Only the buyer can answer a fee-cover request");
        }
        if (rr.getBuyerFeeCoverRequestedAt() == null) {
            throw new InvalidStateException(
                    "The seller hasn't asked you to cover the return fee.");
        }
        if (rr.getBuyerFeeCoverAcceptedAt() != null || rr.getBuyerFeeCoverDeclinedAt() != null) {
            throw new InvalidStateException(
                    "You have already answered the fee-cover request — the answer is final.");
        }

        Instant now = Instant.now();
        if (accept) {
            rr.setBuyerFeeCoverAcceptedAt(now);
            // A pending proposal is moot once the buyer covers the fee — clear the
            // mutable negotiation surface (never the locked agreedFee record).
            rr.setProposedFee(null);
            rr.setFeeProposedAt(null);
        } else {
            rr.setBuyerFeeCoverDeclinedAt(now);
            // Fee never-sent clock: decline hands the matter back toward the
            // seller — resume ONLY if the resulting state is seller-court (a
            // proposal still pending, or the fee locked-unsent). After a
            // decline in deep buyer-court the buyer still owes the proposal,
            // so the clock stays paused until proposeFee resumes it.
            resumeFeeStallClockIfSellerCourt(rr);
        }
        ReturnRequest saved = returnRequestRepository.save(rr);
        log.info("Buyer {} fee-cover request: returnId={}, txId={}",
                accept ? "accepted" : "declined", returnId, tx.getId());

        if (accept) {
            notificationService.createInAppAndEmailNotification(
                    tx.getSeller(),
                    "Buyer Will Cover the Return Fee",
                    "The buyer has agreed to cover the return shipping fee for \""
                            + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "). No fee "
                            + "is owed from you; the buyer can now ship the item back at their own "
                            + "cost. Confirm receipt once it arrives.");
            notificationService.createInAppNotification(
                    tx.getBuyer(),
                    "You're Covering the Return Fee",
                    "You've agreed to cover the return shipping fee for \"" + tx.getItemTitle()
                            + "\" (Transaction ID: " + tx.getId() + "). You can ship the item back "
                            + "now — no payment from the seller is needed.");
        } else {
            notificationService.createInAppAndEmailNotification(
                    tx.getSeller(),
                    "Fee-Cover Request Declined",
                    "The buyer declined to cover the return shipping fee for \""
                            + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "). You "
                            + "remain responsible for it — agree the figure with the buyer so they "
                            + "can enter it, then accept it and send the fee.");
        }
        return saved;
    }

    /**
     * Fee-agreement attestation — the BUYER enters the fee both parties agreed
     * off-platform. Mutable until accepted: a decline clears it and the buyer
     * re-proposes (no round cap — the phone call resolves the figure).
     * Gated: buyer-only, mandated, ACCEPTED, fee owed, not yet agreed
     * (feeAgreedAt null — covers in-flight legacy agreedFee too via the
     * agreedFee check), and no accepted responsibility transfer.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest proposeFee(Long returnId, User buyer, BigDecimal fee) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();
        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException("Only the buyer can propose the return fee");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return has a fee handshake.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "The return fee can only be proposed while the return is ACCEPTED. Current: "
                            + rr.getStatus());
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee to propose.");
        }
        if (rr.getAgreedFee() != null) {
            throw new InvalidStateException(
                    "The return fee has already been agreed and is locked.");
        }
        // Coherence guard: while the seller's fee-cover request awaits the
        // buyer's answer, proposing a fee is ambiguous (it implies declining).
        // The buyer must answer the request explicitly first.
        if (rr.getBuyerFeeCoverRequestedAt() != null
                && rr.getBuyerFeeCoverAcceptedAt() == null
                && rr.getBuyerFeeCoverDeclinedAt() == null) {
            throw new InvalidStateException(
                    "The seller has asked you to cover the return shipping fee — accept or "
                            + "decline that request before proposing a fee.");
        }
        if (fee == null || fee.signum() <= 0) {
            throw new EntityValidationException("The return fee must be a positive amount.");
        }

        rr.setProposedFee(fee);
        rr.setFeeProposedAt(Instant.now());
        // Fee never-sent clock: a (re-)proposal puts the figure with the
        // seller — resume with the banked remainder (no-op before any report).
        resumeFeeStallClockIfSellerCourt(rr);
        ReturnRequest saved = returnRequestRepository.save(rr);
        log.info("Buyer proposed return fee: returnId={}, txId={}, fee={}",
                returnId, tx.getId(), fee);

        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Return Fee Proposed",
                "The buyer has entered NGN " + fee + " as the agreed return shipping fee for \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "). Review it "
                        + "and accept if it matches what you agreed, or decline with a reason if "
                        + "it doesn't.");
        return saved;
    }

    /**
     * Fee-agreement attestation — the SELLER accepts the buyer's proposal.
     * Writes agreedFee (the locked single source every downstream mechanism
     * reads) + feeAgreedAt (the write-once mutual-attestation stamp). From here
     * the existing sent→confirm handshake continues unchanged.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest acceptProposedFee(Long returnId, User seller) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();
        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can accept the proposed fee");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "The proposed fee can only be accepted while the return is ACCEPTED. Current: "
                            + rr.getStatus());
        }
        if (rr.getAgreedFee() != null) {
            throw new InvalidStateException("The return fee has already been agreed.");
        }
        if (rr.getProposedFee() == null) {
            throw new InvalidStateException("There is no proposed fee to accept.");
        }

        Instant now = Instant.now();
        rr.setAgreedFee(rr.getProposedFee());
        rr.setFeeAgreedAt(now);
        ReturnRequest saved = returnRequestRepository.save(rr);
        log.info("Seller accepted proposed return fee: returnId={}, txId={}, fee={}",
                returnId, tx.getId(), rr.getAgreedFee());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Return Fee Agreed",
                "The seller accepted the return shipping fee of NGN " + rr.getAgreedFee()
                        + " for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                        + "). It is now locked as the agreed amount. The seller will transfer it "
                        + "to you and mark it sent; confirm once you've received it.");
        return saved;
    }

    /**
     * Fee-agreement attestation — the SELLER declines the proposal (it doesn't
     * match what was agreed). Reason mandatory; the proposal is cleared so the
     * buyer can re-propose after they've spoken again.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest declineProposedFee(Long returnId, User seller, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();
        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can decline the proposed fee");
        }
        if (rr.getAgreedFee() != null) {
            throw new InvalidStateException("The return fee has already been agreed.");
        }
        if (rr.getProposedFee() == null) {
            throw new InvalidStateException("There is no proposed fee to decline.");
        }
        if (note == null || note.isBlank()) {
            throw new EntityValidationException(
                    "A reason is required when declining the proposed fee — say what doesn't "
                            + "match.");
        }

        BigDecimal declined = rr.getProposedFee();
        rr.setProposedFee(null);
        rr.setFeeProposedAt(null);
        rr.setFeeProposalDeclinedAt(Instant.now());
        rr.setFeeProposalDeclineNote(note.trim());
        // Fee never-sent clock: declining transfers the court to the buyer
        // (re-proposal owed) — pause, banking the remainder (clamped at zero).
        pauseFeeStallClock(rr);
        ReturnRequest saved = returnRequestRepository.save(rr);
        log.info("Seller declined proposed return fee: returnId={}, txId={}, declinedFee={}",
                returnId, tx.getId(), declined);

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Return Fee Proposal Declined",
                "The seller declined the proposed return shipping fee of NGN " + declined
                        + " for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                        + "). Reason: " + note.trim() + ". Please agree the figure with the "
                        + "seller and propose it again.");
        return saved;
    }

    /** Seller records the agreed return-shipping fee (first handshake step). */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest agreeFee(Long returnId, User seller, BigDecimal fee) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can set the return fee");
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee to agree — the buyer ships directly.");
        }
        // Fee-agreement attestation: the fee is no longer seller-recorded. The
        // buyer proposes the agreed figure; the seller accepts or declines.
        // Hard refusal (crafted-POST defense — the UI form is removed); in-flight
        // returns with agreedFee already set are unaffected (this path only
        // mattered while agreedFee was null).
        throw new InvalidStateException(
                "The return fee is now proposed by the buyer and accepted by you — "
                        + "review their proposed amount instead of recording one.");
    }

    /** Seller marks the agreed fee as transferred to the buyer (second step). */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest markFeeSent(Long returnId, User seller, String reference) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can mark the return fee sent");
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee to send.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "The return fee can only be marked sent while the return is ACCEPTED. Current: "
                            + rr.getStatus());
        }
        if (rr.getAgreedFee() == null) {
            throw new InvalidStateException(
                    "Agree the return fee before marking it sent.");
        }
        if (reference == null || reference.isBlank()) {
            throw new EntityValidationException(
                    "A transfer reference is required when marking the fee sent.");
        }
        // Write-once guard (fee-shortfall fix). markFeeSent predates the Stage 2c
        // write-once-audit discipline and had no idempotence check — a re-call
        // silently overwrote feeSentAt/feeReference. That is an audit-erasure hole:
        // once the buyer disputes the amount (feeAmountDisputedReportedAt), the
        // original feeReference IS the contested evidence — the record of the
        // transfer the buyer says was short. A re-mark must not destroy it. There
        // is no legitimate pre-dispute re-mark flow (the UI form vanishes once
        // feeSentAt is set; the controller is one-shot; nothing internal re-calls),
        // so this strands no one — it only blocks a crafted re-POST. The seller's
        // cure for a shortfall is out-of-band (send the balance); the buyer's
        // confirm then attests the amount is correct. The fee is never re-marked.
        if (rr.getFeeSentAt() != null) {
            throw new InvalidStateException(
                    "The return fee has already been marked sent. If the amount was wrong, the "
                            + "buyer can report it — the record of this transfer is kept. Send any "
                            + "balance owed directly; the buyer confirms once they've received the "
                            + "full agreed amount.");
        }

        rr.setFeeSentAt(Instant.now());
        rr.setFeeReference(reference.trim());
        ReturnRequest saved = returnRequestRepository.save(rr);
        log.info("Return fee marked sent: returnId={}, txId={}, ref={}",
                returnId, tx.getId(), reference.trim());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Return Fee Sent",
                "The seller sent the NGN " + rr.getAgreedFee() + " return fee for \""
                        + tx.getItemTitle() + "\" (ref: " + reference.trim()
                        + "). Confirm you've received it, then ship the item back.");

        return saved;
    }

    /** Buyer confirms receipt of the fee — the gate that unlocks shipping (third step). */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest confirmFeeReceived(Long returnId, User buyer) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException("Only the buyer can confirm the return fee");
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee to confirm.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "The return fee can only be confirmed while the return is ACCEPTED. Current: "
                            + rr.getStatus());
        }
        if (rr.getFeeSentAt() == null) {
            throw new InvalidStateException(
                    "The seller hasn't marked the fee sent yet.");
        }

        rr.setFeeConfirmedAt(Instant.now());
        ReturnRequest saved = returnRequestRepository.save(rr);
        log.info("Return fee confirmed received: returnId={}, txId={}", returnId, tx.getId());

        notificationService.createInAppNotification(
                tx.getSeller(),
                "Return Fee Confirmed",
                "The buyer confirmed receipt of the return fee for \"" + tx.getItemTitle()
                        + "\". They can now ship the item back.");

        return saved;
    }

    // ── Seller rejects ──────────────────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest rejectReturn(Long returnId, User seller, String reason) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can reject a return");
        }
        if (rr.getDispute() != null) {
            throw new InvalidStateException(
                    "This return was mandated by a resolved dispute and cannot be rejected. "
                            + "Provide your return address and confirm receipt once the "
                            + "item is back.");
        }
        if (rr.getStatus() != ReturnStatus.REQUESTED) {
            throw new InvalidStateException(
                    "Return can only be rejected from REQUESTED state. Current: "
                            + rr.getStatus());
        }

        rr.setStatus(ReturnStatus.REJECTED);
        rr.setRespondedAt(Instant.now());
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Return rejected: returnId={}, txId={}", returnId, tx.getId());

        String body = "The seller rejected your return for \"" + tx.getItemTitle() + "\".";
        if (reason != null && !reason.isBlank()) {
            body += " Reason: " + reason + ".";
        }
        body += " You can escalate to a dispute if you disagree.";
        notificationService.createInAppAndEmailNotification(tx.getBuyer(), "Return Rejected", body);

        return saved;
    }

    // ── Buyer ships ─────────────────────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest markShipped(Long returnId, User buyer,
                                     String carrierName, String carrierPhone,
                                     BigDecimal cost, String vehicleReg,
                                     String trackingNumber, String senderPhone) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException("Only the buyer can mark a return as shipped");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "Return can only be marked shipped from ACCEPTED state. Current: "
                            + rr.getStatus());
        }
        // Carrier name is always required. The phone requirement differs by leg:
        // a Standard Courier return needs the SENDER's (buyer's) phone (the
        // courier has no single rider); a Local Dispatch or legacy/NONE return
        // needs the CARRIER's (rider's) phone. Branch on the return's own method.
        if (carrierName == null || carrierName.isBlank()) {
            throw new EntityValidationException(
                    "Carrier name is required to mark a return as shipped");
        }
        if (rr.getShippingMethod() == ReturnShippingMethod.STANDARD_COURIER) {
            if (senderPhone == null || senderPhone.isBlank()) {
                throw new EntityValidationException(
                        "Your phone number is required to ship a Standard Courier return.");
            }
        } else {
            if (carrierPhone == null || carrierPhone.isBlank()) {
                throw new EntityValidationException(
                        "Carrier phone is required to mark a return as shipped");
            }
        }

        // Fee-handshake gate (Section 4.3): when the seller owes a return-fee
        // contribution, the buyer can't ship until they've confirmed the fee
        // landed. Read off the return's own faultType (self-contained — no
        // dispute re-derivation); voluntary returns (null fault) and BUYER_FAULT
        // skip naturally. PICKUP returns have no carrier leg and settle no fee,
        // so they're exempt regardless of fault.
        if (tx.getDeliveryMode() != DeliveryMode.PICKUP
                && sellerOwesReturnFee(rr)
                && rr.getFeeConfirmedAt() == null) {
            throw new InvalidStateException(
                    "Confirm you've received the return fee from the seller before shipping.");
        }

        // The buyer engages the carrier in the return direction, so the
        // logistics record is born here. Cost is recorded for reference only —
        // settlement is out-of-band (the 4.3 fee handshake). orElseGet keeps a
        // stray pre-existing row (legacy accept-time creation) reusable rather
        // than violating the unique return_request_id constraint.
        Instant now = Instant.now();
        ReturnLogistics logistics = returnLogisticsRepository.findByReturnRequestId(returnId)
                .orElseGet(ReturnLogistics::new);
        logistics.setReturnRequest(rr);
        logistics.setCarrierName(carrierName.trim());
        // Set the phone that matches the leg (validated above) and NULL the other,
        // so a reused legacy row can't carry a stale rider phone beside the
        // sender's (both columns are nullable).
        if (rr.getShippingMethod() == ReturnShippingMethod.STANDARD_COURIER) {
            logistics.setSenderPhone(senderPhone.trim());
            logistics.setCarrierPhone(null);
        } else {
            logistics.setCarrierPhone(carrierPhone.trim());
            logistics.setSenderPhone(null);
        }
        // Standard Courier returns carry a tracking number (their trail, the
        // return-leg analogue of the forward one); Local Dispatch returns use a
        // collection code instead and carry none. Branch on the RETURN's own
        // shipping method — never the transaction's forward deliveryMode; the
        // legs are independent. Rules (normalise, format, global uniqueness across
        // both pools) come from the shared service. logistics.getId() may be null
        // for a brand-new record, which isTakenAnywhere handles null-safely.
        if (rr.getShippingMethod() == ReturnShippingMethod.STANDARD_COURIER) {
            if (trackingNumber == null || trackingNumber.isBlank()) {
                throw new EntityValidationException(
                        "A tracking number is required to ship a Standard Courier return.");
            }
            String normalisedTracking = trackingNumberService.normalise(trackingNumber);
            trackingNumberService.validateFormat(normalisedTracking);
            if (trackingNumberService.isTakenAnywhere(
                    normalisedTracking, null, logistics.getId())) {
                throw new EntityValidationException(
                        "This tracking number is already linked to another shipment.");
            }
            logistics.setTrackingNumber(normalisedTracking);
        }
        // Vehicle reg is optional and only meaningful for Local Dispatch returns;
        // store it when provided, leave null otherwise.
        logistics.setVehicleReg(
                (vehicleReg != null && !vehicleReg.isBlank()) ? vehicleReg.trim() : null);
        // Server guard (defense-in-depth for the buyer-side readonly auto-fill):
        // when the seller funded the return fee (4.3 handshake), the recorded cost
        // IS the agreed fee — force it, so a tampered POST can't record a different
        // figure than was settled. Voluntary/BUYER_FAULT returns (no agreedFee) keep
        // the buyer's self-reported value. Reference-only field; no money path.
        if (sellerOwesReturnFee(rr) && rr.getAgreedFee() != null) {
            cost = rr.getAgreedFee();
        }
        logistics.setCost(cost != null ? cost : BigDecimal.ZERO);
        logistics.setStatus(LogisticsStatus.IN_TRANSIT);
        logistics.setAssignedAt(now);
        returnLogisticsRepository.save(logistics);

        // Local Dispatch returns get a collection code (the return-leg analogue
        // of forward PICKUP): generated here, conveyed by the buyer, entered by
        // the seller at confirm-receipt. Standard Courier returns rely on the
        // tracking number instead — no code. Read the RETURN's own method, not
        // the transaction's forward deliveryMode (independent legs).
        String issuedCode = null;
        String issuedIdentityCode = null;
        if (rr.getShippingMethod() == ReturnShippingMethod.LOCAL_DISPATCH) {
            issuedCode = generateReturnCollectionCode();
            rr.setReturnCollectionCode(issuedCode);
            // Second independent draw for the return identity code (the rider's
            // doorstep identity check). Same generator, separate draw, so the two
            // codes differ. Never entered on the platform — display only.
            issuedIdentityCode = generateReturnCollectionCode();
            rr.setReturnIdentityCode(issuedIdentityCode);
        }

        rr.setStatus(ReturnStatus.IN_TRANSIT);
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Return shipped: returnId={}, txId={}, carrier={}, localDispatchCode={}",
                returnId, tx.getId(), carrierName.trim(), issuedCode != null);

        // Seller notification — for Local Dispatch, the collection code now goes
        // DIRECTLY to the seller (the party who enters it), no longer relayed via
        // the buyer. Mirrors the forward leg, where the delivery code goes straight
        // to the buyer who enters it. The seller enters this on confirm-receipt to
        // release the refund.
        String sellerBody = "The buyer has shipped the return for \"" + tx.getItemTitle()
                + "\" via " + carrierName.trim() + ". ";
        sellerBody += (issuedCode != null)
                ? "When it arrives and you've checked it, enter your 8-character return "
                + "collection code " + issuedCode + " on the transaction page to confirm "
                + "receipt and release the buyer's refund. Keep it private — it is your "
                + "release key, not for the rider."
                : "Confirm receipt once it arrives.";
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(), "Return Shipped", sellerBody);

        // Identity code (Local Dispatch return) — the rider's doorstep identity
        // check, sent to BOTH parties with roles flipped vs the forward leg: on a
        // return the BUYER is the sender (gives it to the rider) and the SELLER is
        // the receiver (shows it at the door). Never entered on the platform.
        if (issuedIdentityCode != null) {
            // Buyer's copy — the sender, gives it to the rider.
            notificationService.createInAppAndEmailNotification(
                    tx.getBuyer(),
                    "Return Identity Code",
                    "Your return identity code for \"" + tx.getItemTitle() + "\" is: "
                            + issuedIdentityCode + ". Give this to your dispatch rider — the "
                            + "seller checks it when the item is delivered, to confirm the rider "
                            + "is handing it to the right person. This is not entered anywhere; "
                            + "it is just an identity check at the door.");
            // Seller's copy — the receiver, shows it at the door.
            notificationService.createInAppAndEmailNotification(
                    tx.getSeller(),
                    "Return Identity Code",
                    "The return identity code for \"" + tx.getItemTitle() + "\" is: "
                            + issuedIdentityCode + ". When the rider delivers the returned item, "
                            + "show them this code to confirm you are the right recipient before "
                            + "they hand it over. This is separate from your return collection "
                            + "code, which you enter to confirm receipt.");
        }

        return saved;
    }

    // ── Seller confirms receipt (triggers refund flip) ──────────────────

    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest confirmReceived(Long returnId, User seller, String collectionCode,
                                         String clientIp) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException(
                    "Only the seller can confirm return receipt");
        }
        if (rr.getStatus() != ReturnStatus.IN_TRANSIT) {
            throw new InvalidStateException(
                    "Return can only be confirmed received from IN_TRANSIT state. Current: "
                            + rr.getStatus());
        }

        // Re-judgment guard: once an admin has re-opened the mandated return's
        // dispute for re-judgment (reJudgmentOpenedAt set), the matter is formally
        // under admin review and the outcome is theirs to decide. A unilateral
        // seller confirm here would release the buyer's refund and short-circuit
        // the re-judgment entirely. The template hides the confirm form in this
        // state; this enforces it server-side. NOTE: a merely-pending wrong-item
        // report (wrongItemReportedAt set, reJudgmentOpenedAt still null) does NOT
        // block confirm — a seller may withdraw the objection by confirming, which
        // is harmless (it just releases the refund they were entitled to dispute).
        if (rr.getDispute() != null && rr.getDispute().getReJudgmentOpenedAt() != null) {
            throw new InvalidStateException(
                    "This return's dispute has been re-opened for re-judgment and is under admin "
                            + "review. Receipt can't be confirmed while the re-judgment is in "
                            + "progress — the admin will decide the outcome.");
        }

        // Local Dispatch returns require the buyer's collection code (the return-
        // leg analogue of forward PICKUP). Case-insensitive compare against the
        // stored code; wrong/blank code → plain rejection, the return stays
        // IN_TRANSIT for a retry. Standard Courier returns have no code (tracking
        // is their trail), so they skip this and confirm directly.
        if (rr.getShippingMethod() == ReturnShippingMethod.LOCAL_DISPATCH) {
            if (collectionCode == null || collectionCode.isBlank()) {
                throw new EntityValidationException(
                        "Enter the buyer's 8-character return collection code to confirm receipt.");
            }
            if (rr.getReturnCollectionCode() == null) {
                // Platform data error, not a seller mistake: a LOCAL_DISPATCH
                // return in transit is always issued a code at ship time. This
                // is deliberately NOT recorded as a wrong attempt.
                throw new IllegalStateException(
                        "Return " + returnId + " is IN_TRANSIT via LOCAL_DISPATCH but has "
                                + "no collection code on file.");
            }
            int returnFailures = rr.getReturnCodeFailedAttempts() == null
                    ? 0 : rr.getReturnCodeFailedAttempts();
            if (returnFailures >= EscrowConstants.MAX_WRONG_CODE_ATTEMPTS) {
                throw new InvalidStateException(
                        "Too many incorrect attempts. This code is locked - contact support.");
            }
            if (!rr.getReturnCollectionCode().equalsIgnoreCase(collectionCode.trim())) {
                // Persist the increment in a separate transaction via the self-
                // proxy; this transaction rolls back on the throw below. Direct
                // this.increment(...) would bypass the proxy and be erased.
                self.incrementReturnCodeFailedAttempts(returnId);
                auditService.recordVerificationFailure(seller,
                        "return collection code check",
                        "return:" + returnId, clientIp);
                throw new EntityValidationException(
                        "That return collection code doesn't match. Check the code with the "
                                + "buyer and try again.");
            }
            // Correct code — clear the wrong-guess counter (same transaction as
            // the successful completion below, which commits).
            rr.setReturnCodeFailedAttempts(0);
        }

        Instant now = Instant.now();

        // Mark the logistics record delivered
        ReturnLogistics logistics = returnLogisticsRepository.findByReturnRequestId(returnId)
                .orElseThrow(() -> new IllegalStateException(
                        "No return logistics for return " + returnId));
        logistics.setStatus(LogisticsStatus.DELIVERED);
        logistics.setDeliveredAt(now);
        returnLogisticsRepository.save(logistics);

        // Mark the return completed
        rr.setStatus(ReturnStatus.COMPLETED);
        rr.setCompletedAt(now);
        ReturnRequest saved = returnRequestRepository.save(rr);

        // Flip the escrow from RELEASED back to REFUNDED — the platform's
        // intent to refund. For a MANDATED return, the Refund row is recorded
        // below (inside the dispute != null branch) and the refund engine moves
        // the money. For a VOLUNTARY return, this flip currently has NO refund
        // record behind it (tx stays COMPLETED, seller was already paid) — a
        // known registered inconsistency pending its own fix.
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No escrow record for transaction " + tx.getId()));
        escrow.setStatus(EscrowStatus.REFUNDED);
        escrow.setRefundedAt(now);
        escrowRecordRepository.save(escrow);

        // A dispute-mandated return (FAVOUR_BUYER "refund after return") reverses
        // the deal: once the item is confirmed back, the transaction itself is
        // refunded. Voluntary buyer-raised returns leave the transaction COMPLETED
        // (its forward lifecycle already finished) — only the escrow flips.
        if (rr.getDispute() != null) {
            // Set completedAt on the tx terminal flip — same fix as
            // adminForceCompleteReturn. Natural confirm path: NO forceCompletedAt
            // (its absence is what marks this as a genuine seller confirmation, vs
            // the force path which sets it).
            tx.setStatus(TransactionStatus.REFUNDED);
            tx.setCompletedAt(now);
            transactionRepository.save(tx);
            refundService.recordRefundFor(tx, tx.getAgreedAmount(),
                    "Mandated return " + rr.getId() + " completed — refund released to "
                            + "the buyer.");
            log.info("Mandated return completed — tx flipped to REFUNDED: returnId={}, txId={}",
                    returnId, tx.getId());
        }

        log.info("Return completed: returnId={}, txId={}, escrowStatus=REFUNDED",
                returnId, tx.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Refund Processing",
                "Your return for \"" + tx.getItemTitle() + "\" is complete. "
                        + "Your refund of NGN " + tx.getAgreedAmount()
                        + " is being processed and will reach you shortly.");
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Return Completed",
                "The return of \"" + tx.getItemTitle() + "\" has been confirmed. "
                        + "The buyer's payment is being refunded.");

        // Admin audit-trail visibility (obs 17a): close the loop the stale-
        // mandated-return monitor opened — admins are told when a return stalls,
        // so they should also see when one completes. No admin action is needed;
        // this is for the record. Mirrors the findByRole(ADMIN) fan-out used by
        // the dispute-notify and stale-return paths.
        String adminBody = (rr.getDispute() != null)
                ? "Mandated return ID: " + rr.getId() + " on transaction \"" + tx.getItemTitle()
                + "\" (Transaction ID: " + tx.getId() + ") is complete — the item is back and the buyer's "
                + "refund has been triggered."
                : "Return ID: " + rr.getId() + " on transaction \"" + tx.getItemTitle()
                + "\" (Transaction ID: " + tx.getId() + ") is complete — the item is back with the seller.";
        for (User admin : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppAndEmailNotification(
                    admin, "Return Completed", adminBody);
        }

        return saved;
    }

    // ── Admin levers on a stalled mandated return (#16) ─────────────────

    /**
     * Admin force-completes a stalled mandated return whose item is in transit
     * but the seller hasn't confirmed receipt — releasing the buyer's refund
     * that the seller's inaction is blocking. Does exactly what
     * confirmReceived's success path does (escrow → REFUNDED, return →
     * COMPLETED, tx → REFUNDED), but on the admin's authority rather than the
     * seller's confirmation. The escrow semantics are deliberately identical to
     * confirmReceived so the two paths can't diverge.
     *
     * <p>Gated to a mandated return (dispute != null) in IN_TRANSIT — the only
     * state where there is something shipped to receive. Admin-only.
     *
     * <p>Why this is safe to apply unilaterally pre-#16b: seller inaction on an
     * arrived item is non-contested BY CONSTRUCTION right now — the seller has
     * no channel yet to raise a wrong-item objection, so an IN_TRANSIT return
     * the seller hasn't confirmed is unobjected-to, and force-complete is
     * correct. This is NOT "the return state tells us the lever is safe" — it's
     * "absent a seller objection channel, inaction is non-contestation."
     *
     * <p>#16b: when the seller gains a wrong-item report channel, this method
     * MUST additionally refuse when a pending seller wrong-item report exists —
     * that is the point at which seller inaction stops being unobjected-to and
     * the wrong-item case becomes a contested matter routed to re-judgment.
     *
     * <p>TWO refusals now gate this lever, and they compose:
     * (1) #16b wrong-item refusal — a pending seller wrong-item report
     *     (wrongItemReportedAt) makes the matter CONTESTED; it routes to
     *     re-judgment, never force-complete. Unconditional on the report's
     *     existence.
     * (2) Stage 2 cure gate — force-complete for seller-won't-confirm requires
     *     that the buyer has REPORTED it (sellerWontConfirmReportedAt set) AND
     *     the seller's cure window has elapsed. This is the IN_TRANSIT mirror of
     *     adminVoidReturnForNonPerformance's ACCEPTED cure gate: the cure is the
     *     confirmReceived transition, so reaching the elapsed window without a
     *     COMPLETED means the seller didn't cure. Reads the SAME
     *     EscrowConstants.RETURN_CURE_WINDOW_HOURS the void lever reads — one
     *     source, so gate and countdown can't drift.
     * Gate (1) is checked first: a contested wrong-item report blocks
     * force-complete regardless of any won't-confirm report.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest adminForceCompleteReturn(Long returnId, User admin) {
        requireAdminRole(admin, "force-complete a return");
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can be force-completed by an admin.");
        }
        if (rr.getStatus() != ReturnStatus.IN_TRANSIT) {
            throw new InvalidStateException(
                    "A return can only be force-completed while it is IN_TRANSIT (the item is "
                            + "on its way back). Current: " + rr.getStatus());
        }
        // #16b — completes the TODO left in #16. Force-complete was safe pre-#16b
        // because seller inaction on an arrived item was non-contested by
        // construction (no objection channel). Now the seller CAN object via a
        // wrong-item report: an arrived item the seller has reported as wrong is
        // a CONTESTED matter that must go to admin re-judgment, not be unilaterally
        // force-completed. Refuse when a report is pending.
        if (rr.getWrongItemReportedAt() != null) {
            throw new InvalidStateException(
                    "This return has a pending wrong-item report from the seller and can't be "
                            + "force-completed — re-open the dispute for re-judgment instead.");
        }

        // Stage 2c delivery-hold gate. A returnHoldUntil set by an admin blocks
        // force-complete entirely — the mirror of resolve refusing while a dispute
        // is DEFERRED. The hold exists precisely to stop force-completing a seller
        // who may never have received the item (courier delay); it must be lifted
        // (liftReturnHold) before the money lever is reachable, and the lift
        // restarts the cure window fresh. Checked before the cure gate: a held
        // return is blocked regardless of how much cure time has elapsed.
        if (rr.getReturnHoldUntil() != null) {
            throw new InvalidStateException(
                    "This return is on a delivery hold until " + rr.getReturnHoldUntil()
                            + " (the returned item may still be in transit). Lift the hold before "
                            + "force-completing.");
        }

        // Stage 2 cure-window gate (mirror of adminVoidReturnForNonPerformance).
        // Force-complete for seller-won't-confirm requires (1) the buyer reported
        // it, and (2) the seller's cure window has elapsed since. The cure is the
        // confirmReceived transition — if the seller had confirmed, the return
        // would be COMPLETED and the status check above would already have failed,
        // so reaching here means the cure did NOT happen. Reads its OWN fields
        // (sellerWontConfirmReportedAt for existence, sellerWontConfirmCureDeadline
        // for timing), not nonPerformanceReportedAt — the seller's spent ACCEPTED
        // buyer-never-shipped report (if any, from a cure-then-stall path) is inert
        // here. Stage 2c: the deadline is now the PERSISTED, mutable field (set at
        // report time, restarted fresh on hold-lift), NOT a recomputation — so this
        // gate and the seller-side countdown read one source and can't drift when a
        // hold shifts the deadline (obs-19 rule). reportedAt and cureDeadline move
        // in lockstep (both null or both set), so the existence check covers both.
        if (rr.getSellerWontConfirmReportedAt() == null) {
            throw new InvalidStateException(
                    "This return can't be force-completed — no seller-won't-confirm report has "
                            + "been made. The buyer must report first, which starts the seller's "
                            + "cure window.");
        }
        Instant cureDeadline = rr.getSellerWontConfirmCureDeadline();
        if (cureDeadline != null && Instant.now().isBefore(cureDeadline)) {
            throw new InvalidStateException(
                    "The seller's cure window hasn't elapsed yet — they have until " + cureDeadline
                            + " to confirm receipt. It can't be force-completed before then.");
        }

        Instant now = Instant.now();

        // Mark logistics delivered (mirrors confirmReceived). The logistics row
        // exists because IN_TRANSIT is reached only via markShipped, which
        // creates it.
        ReturnLogistics logistics = returnLogisticsRepository.findByReturnRequestId(returnId)
                .orElseThrow(() -> new IllegalStateException(
                        "No return logistics for return " + returnId));
        logistics.setStatus(LogisticsStatus.DELIVERED);
        logistics.setDeliveredAt(now);
        returnLogisticsRepository.save(logistics);

        rr.setStatus(ReturnStatus.COMPLETED);
        rr.setCompletedAt(now);
        // Discriminator: this terminal was reached by admin force-complete, NOT
        // by the seller's confirmReceived. The COMPLETED-state alert reads this
        // to show admin-completed wording instead of "the seller confirmed."
        rr.setForceCompletedAt(now);
        ReturnRequest saved = returnRequestRepository.save(rr);

        // Escrow flip — identical to confirmReceived: RELEASED → REFUNDED.
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No escrow record for transaction " + tx.getId()));
        escrow.setStatus(EscrowStatus.REFUNDED);
        escrow.setRefundedAt(now);
        escrowRecordRepository.save(escrow);

        // Mandated return → the deal reverses: tx → REFUNDED (same as
        // confirmReceived's dispute-mandated branch). Set completedAt — the
        // transaction has reached its terminal state; completedAt is read only
        // as a terminal-timestamp for the lifecycle timeline (never as a
        // success/"seller paid" signal), so REFUNDED setting it is correct, not
        // a conflation. Without it, transactions.completed_at stays NULL on a
        // force-completed refund.
        tx.setStatus(TransactionStatus.REFUNDED);
        tx.setCompletedAt(now);
        transactionRepository.save(tx);

        refundService.recordRefundFor(tx, tx.getAgreedAmount(),
                "Mandated return " + rr.getId() + " force-completed by admin — refund "
                        + "released to the buyer.");

        log.info("Admin force-completed mandated return: returnId={}, txId={}, adminId={}",
                returnId, tx.getId(), admin.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Refund Released",
                "An admin has released your refund for \"" + tx.getItemTitle() + "\" (Transaction ID: "
                        + tx.getId() + ") — the returned item was confirmed delivered and the "
                        + "seller had not confirmed receipt. Your refund of NGN "
                        + tx.getAgreedAmount() + " is being processed.");
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Return Completed by Admin",
                "An admin confirmed the return of \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                        + ") as received and released the buyer's refund, because the return was "
                        + "in transit and had not been confirmed.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser, "Mandated Return Force-Completed",
                    "Mandated return ID: " + rr.getId() + " on transaction ID: " + tx.getId()
                            + " was force-completed by " + admin.getFullName()
                            + " — buyer refunded.");
        }

        return saved;
    }

    /**
     * Stage 2c — admin places a reverse-logistics DELIVERY HOLD on an IN_TRANSIT
     * mandated return. The return-leg analogue of DisputeService.deferDispute:
     * while returnHoldUntil is set, adminForceCompleteReturn refuses (the money
     * lever is blocked), exactly as resolve refuses while a dispute is DEFERRED.
     *
     * <p>Closes the correctness hole where a seller-won't-confirm cure clock can
     * elapse and force-complete a seller who never received the item (courier
     * delay): the admin, seeing the return may genuinely still be in transit,
     * holds instead of force-completing or doing nothing.
     *
     * <p>Gated to a mandated return (dispute != null) in IN_TRANSIT — the only
     * state force-complete can fire from, so the only state a hold needs to block.
     * Admin-only. Deliberately does NOT require a seller-won't-confirm report to
     * exist: an admin may hold a plainly-delayed IN_TRANSIT return on their own
     * read of the tracking, before any buyer report. The fresh-cure-restart on
     * lift is conditional on a report existing (no clock to restart otherwise) —
     * that conditional lives in liftReturnHold, never here, so it can't
     * over-narrow hold imposition.
     *
     * <p>holdUntil is a display-hint only — nothing auto-fires when it passes; an
     * admin explicitly lifts the hold. A null holdUntil takes the flat default
     * horizon; a past holdUntil is rejected (a hold into the past is meaningless).
     * Both parties are notified.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest adminHoldReturn(Long returnId, User admin, Instant holdUntil) {
        requireAdminRole(admin, "place a return on delivery hold");
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can be placed on a delivery hold.");
        }
        if (rr.getStatus() != ReturnStatus.IN_TRANSIT) {
            throw new InvalidStateException(
                    "A return can only be placed on a delivery hold while it is IN_TRANSIT (the "
                            + "item is on its way back). Current: " + rr.getStatus());
        }
        Instant until = (holdUntil != null) ? holdUntil : defaultReturnHoldUntil();
        if (until.isBefore(Instant.now())) {
            throw new EntityValidationException(
                    "The hold-until time must be in the future.");
        }

        rr.setReturnHoldUntil(until);
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Admin placed delivery hold on mandated return: returnId={}, txId={}, "
                + "holdUntil={}, adminId={}", returnId, tx.getId(), until, admin.getId());

        // Per-party copy — the two sides have genuinely different positions under
        // a hold. The buyer waits (nothing to do, refund protected); the seller is
        // NOT frozen (the hold only blocks the admin's force-complete lever, not
        // the seller's own confirmReceived/reportWrongItem), so telling the seller
        // "no action needed" would be false. Split rather than send one body.
        String holdBuyerBody = "The return of \"" + tx.getItemTitle() + "\" (Transaction ID: "
                + tx.getId() + ") has been placed on a delivery hold until " + HOLD_FMT.format(until)
                + " to allow for courier delays — the item may still be reaching the seller. No "
                + "action is needed from you; your refund is protected and will be released once the "
                + "return completes.";
        String holdSellerBody = "The return of \"" + tx.getItemTitle() + "\" (Transaction ID: "
                + tx.getId() + ") has been placed on a delivery hold until " + HOLD_FMT.format(until)
                + " to allow for courier delays. The hold only pauses an admin from completing the "
                + "return on your behalf — it does not stop you acting. If the item arrives, you can "
                + "still confirm receipt (if it's in good condition) or report a wrong item (if it "
                + "isn't). If you've been asked to confirm receipt, that window restarts fresh when "
                + "the hold is lifted.";
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(), "Return On Delivery Hold", holdBuyerBody);
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(), "Return On Delivery Hold", holdSellerBody);

        return saved;
    }

    /**
     * Stage 2c — admin lifts a delivery hold (liftReturnHold ⇄ adminHoldReturn,
     * the return-leg analogue of DisputeService.resumeDispute). Clears
     * returnHoldUntil so adminForceCompleteReturn is reachable again, and — IFF a
     * seller-won't-confirm report exists — RESTARTS the seller's cure window fresh
     * (now + RETURN_CURE_WINDOW_HOURS), mirroring how resumeDispute restarts the
     * counterparty's responseDeadline. The fresh restart is the whole point: the
     * hold must not have consumed the seller's action time, so on lift the seller
     * gets a full window to confirm receipt.
     *
     * <p>The restart writes the MUTABLE sellerWontConfirmCureDeadline field, NOT
     * the write-once sellerWontConfirmReportedAt audit — the report's "when it was
     * made" stays intact; only the deadline moves. If no report exists (the admin
     * held a plainly-delayed return pre-report), there is no cure clock to
     * restart, so the deadline is left untouched (null) — the conditional is what
     * keeps hold-imposition unconditional on a report while the restart stays
     * conditional on one.
     *
     * <p>Admin-only. Requires an active hold (returnHoldUntil != null). Both
     * parties notified.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest liftReturnHold(Long returnId, User admin) {
        requireAdminRole(admin, "lift a return delivery hold");
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (rr.getReturnHoldUntil() == null) {
            throw new InvalidStateException(
                    "This return is not on a delivery hold.");
        }

        Instant now = Instant.now();
        rr.setReturnHoldUntil(null);
        // Fresh cure restart — only when a report exists to restart. Writes the
        // mutable deadline field, leaving the write-once reportedAt audit intact.
        boolean cureRestarted = false;
        if (rr.getSellerWontConfirmReportedAt() != null) {
            rr.setSellerWontConfirmCureDeadline(
                    now.plus(EscrowConstants.RETURN_CURE_WINDOW_HOURS, ChronoUnit.HOURS));
            cureRestarted = true;
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Admin lifted delivery hold on mandated return: returnId={}, txId={}, "
                + "cureRestarted={}, adminId={}", returnId, tx.getId(), cureRestarted, admin.getId());

        String liftBody = "The delivery hold on the return of \"" + tx.getItemTitle()
                + "\" (Transaction ID: " + tx.getId() + ") has been lifted.";
        if (cureRestarted) {
            liftBody += " The seller now has " + EscrowConstants.RETURN_CURE_WINDOW_HOURS
                    + " hours to confirm receipt before an admin may release the buyer's refund.";
        }
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(), "Return Delivery Hold Lifted", liftBody);
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(), "Return Delivery Hold Lifted", liftBody);

        return saved;
    }

    /**
     * Stage 2c hardening — the BUYER reports that the seller never accepted the
     * mandated return (never provided a return address), leaving the buyer stuck
     * at REQUESTED: they can't ship to an address they don't have. This is a
     * RESPONSE-GATE (mirroring the #16b dispute re-judgment shape, return-side),
     * NOT a cure-or-elapse report — because the outcome it can reach
     * (adminKeepBothForSellerNonAcceptance → buyer keeps item AND refund) is the
     * system's only punitive, irreversible, non-zero-sum terminal, so the seller
     * must get a real accept-or-contest chance before it. This method RECORDS the
     * report and opens the seller's response window (sets the mutable
     * sellerAcceptResponseDeadline = now + responseWindowHours, the SAME config
     * the dispute response-gate reads). The seller then either accepts (existing
     * acceptReturn → ACCEPTED, mooting this) or contests (contestNeverAccepted).
     *
     * <p>Gated to a mandated return (dispute != null) in REQUESTED. Buyer-only.
     * One report per return (idempotence).
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest reportSellerNeverAccepted(Long returnId, User buyer, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException(
                    "Only the buyer can report that the seller never accepted the return.");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can have a seller-never-accepted report.");
        }
        if (rr.getStatus() != ReturnStatus.REQUESTED) {
            throw new InvalidStateException(
                    "A seller-never-accepted report can only be made while the return is "
                            + "REQUESTED (the seller hasn't yet provided a return address). Current: "
                            + rr.getStatus());
        }
        if (rr.getSellerNeverAcceptedReportedAt() != null) {
            throw new InvalidStateException(
                    "A seller-never-accepted report has already been made for this return.");
        }
        if (Instant.now().isBefore(rr.getCreatedAt()
                .plus(Duration.ofMinutes(EscrowConstants.RETURN_REPORT_GRACE_MINUTES)))) {
            throw new InvalidStateException(
                    "Please give the seller at least "
                            + EscrowConstants.RETURN_REPORT_GRACE_MINUTES
                            + " minutes to provide a return address before reporting.");
        }

        Instant reportNow = Instant.now();
        rr.setSellerNeverAcceptedReportedAt(reportNow);
        rr.setSellerAcceptResponseDeadline(
                reportNow.plus(responseWindowHours, ChronoUnit.HOURS));
        if (note != null && !note.isBlank()) {
            rr.setSellerNeverAcceptedNote(note.trim());
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Buyer reported seller-never-accepted on mandated return: returnId={}, txId={}, "
                + "buyerId={}", returnId, tx.getId(), buyer.getId());

        // Seller prompt — the party who must act needs to know what cures it
        // (accept the return / provide the address), the window, the channel to
        // contest if the buyer is wrong, and the consequence of silence (an admin
        // may rule they forfeit — buyer keeps item AND refund).
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Action Needed — Accept or Contest the Return",
                "The buyer reports you haven't provided a return address for the return of \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "). Within "
                        + responseWindowHours + " hours, either accept the return (provide your "
                        + "return address) or contest this report. If you do neither, an admin may "
                        + "rule that you forfeit — the buyer would keep both the item and the refund.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser,
                    "Seller-Never-Accepted Report on Mandated Return",
                    "The buyer reports the seller never provided a return address on transaction ID: "
                            + tx.getId() + " (\"" + tx.getItemTitle() + "\"). The seller has "
                            + responseWindowHours + "h to accept or contest; after that, if silent, "
                            + "the return may be ruled a seller forfeiture — buyer keeps item and "
                            + "refund (Return ID: " + rr.getId() + ").");
        }

        return saved;
    }

    /**
     * Obs 11 (Stage 2c hardening follow-on) — the BUYER reports that the seller
     * accepted the return (provided an address) but is STALLING the out-of-band
     * return-fee handshake, so the buyer still can't ship: markShipped hard-blocks
     * on feeConfirmedAt for a fee-owed return, and the seller hasn't even marked
     * the fee sent. The ACCEPTED-state sibling of reportSellerNeverAccepted's
     * REQUESTED "no address" report — both are buyer-raised "the seller is blocking
     * my return" assertions, in the two states where a seller can strand the buyer.
     *
     * <p>DELIBERATELY LIGHTER than the never-accepted channel (Obs 11 design,
     * Option B): an admin-attention TRIGGER only. It records the report and
     * notifies — it does NOT open a response window, support a contest, or arm the
     * keep-both forfeiture terminal. Fee-stall fault is murkier than the clean
     * "no address" case (seller never sent? buyer not confirming a fee that
     * arrived? out-of-band payment failure?), too murky to auto-arm an
     * irreversible double-loss terminal. The admin weighs it on evidence; this
     * report is the signal that the (parked) proof-upload stage's resolution path
     * will consume. No new lever is created here.
     *
     * <p>GATED: mandated return (dispute != null), ACCEPTED, the seller owes a fee
     * (sellerOwesReturnFee — SELLER_FAULT/SHARED), and feeSentAt IS NULL. The
     * feeSentAt == null gate is the UNFAIRNESS GUARD: once the seller has marked
     * the fee sent, the ball is in the BUYER's court (they must confirm receipt),
     * so a stall there is the buyer's, not the seller's — this report must not be
     * available then. Buyer-only. One report per return (idempotence).
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest reportFeeStall(Long returnId, User buyer, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException(
                    "Only the buyer can report a return-fee stall.");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can have a return-fee-stall report.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "A return-fee-stall report can only be made while the return is ACCEPTED (the "
                            + "seller provided an address but the fee handshake hasn't completed). "
                            + "Current: " + rr.getStatus());
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee, so there is no fee stall to report — the "
                            + "buyer ships directly.");
        }
        if (rr.getFeeSentAt() != null) {
            throw new InvalidStateException(
                    "The seller has already marked the return fee sent — confirm whether you've "
                            + "received it. There is no seller fee stall to report at this point.");
        }
        // Fairness guard (mirrors the feeSentAt gate): while the seller's
        // fee-cover request awaits the buyer's answer, the ball is in the
        // BUYER's court — a stall report against the seller would be unfair.
        if (rr.getBuyerFeeCoverRequestedAt() != null
                && rr.getBuyerFeeCoverAcceptedAt() == null
                && rr.getBuyerFeeCoverDeclinedAt() == null) {
            throw new InvalidStateException(
                    "The seller has asked you to cover the return shipping fee — answer that "
                            + "request first. There is no seller stall while it awaits your answer.");
        }
        // Seller-court arming gate (fee never-sent terminal): the clock this
        // report arms measures SELLER-court time only, so it can only be filed
        // from a seller-court sub-state — a pending proposal or a locked-unsent
        // fee. With no figure in front of the seller, the pending move is the
        // buyer's own (propose), and arming would run a clock against the
        // wrong party.
        if (!isFeeStallSellerCourt(rr)) {
            throw new InvalidStateException(
                    "There's no seller stall to report yet — no fee is in front of the seller. "
                            + "Propose the agreed return fee first; if the seller then sits on it, "
                            + "you can report the stall.");
        }
        if (rr.getFeeStallReportedAt() != null) {
            throw new InvalidStateException(
                    "A return-fee-stall report has already been made for this return.");
        }

        Instant reportNow = Instant.now();
        rr.setFeeStallReportedAt(reportNow);
        // Arm the cure clock RUNNING (ball is the seller's by the gate above).
        // Single source: the forfeiture gate and the seller countdown read this
        // deadline; the pause/resume helpers are the only movers.
        rr.setFeeStallCureDeadline(
                reportNow.plus(EscrowConstants.RETURN_CURE_WINDOW_HOURS, ChronoUnit.HOURS));
        if (note != null && !note.isBlank()) {
            rr.setFeeStallNote(note.trim());
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Buyer reported return-fee-stall on mandated return: returnId={}, txId={}, "
                + "buyerId={}", returnId, tx.getId(), buyer.getId());

        // Seller prompt — names what unblocks the buyer (agree + send the fee, or
        // mark it sent if already transferred) so the seller can self-cure before
        // an admin intervenes. No deadline/consequence language: Option B arms no
        // automatic terminal, so promising one would be false.
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Action Needed — Send the Return Shipping Fee",
                "The buyer reports they're waiting on the return shipping fee for \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + ") and can't ship the item "
                        + "back until it's settled. You have "
                        + EscrowConstants.RETURN_CURE_WINDOW_HOURS + " hours (counting only while "
                        + "the next move is yours) to act — accept or decline the proposed fee, "
                        + "send the agreed fee and mark it sent, or ask the buyer to cover it. If "
                        + "the fee stays unsent past your window, an admin may rule a forfeiture: "
                        + "the buyer would be refunded AND keep the item.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser,
                    "Return-Fee-Stall Report on Mandated Return",
                    "The buyer reports the seller is stalling the return shipping fee on transaction "
                            + "ID: " + tx.getId() + " (\"" + tx.getItemTitle() + "\") — the return is ACCEPTED but "
                            + "the fee handshake hasn't completed, so the buyer can't ship. The "
                            + "seller's " + EscrowConstants.RETURN_CURE_WINDOW_HOURS + "h cure "
                            + "window is armed (it runs only while the next move is theirs); once "
                            + "elapsed, a never-sent forfeiture may be ruled "
                            + "(Return ID: " + rr.getId() + ").");
        }

        return saved;
    }

    /**
     * Item C (Obs 11 follow-on) — the SELLER reports that they've sent the return
     * fee (feeSentAt set) but the buyer won't confirm receiving it (feeConfirmedAt
     * still null), so the return can't progress: the buyer's confirm is the gate
     * that unlocks markShipped, and the seller is stuck having transferred money
     * with nothing moving. The exact mirror of reportFeeStall — same Option B
     * lighter shape (admin-attention trigger only; no response window, no contest,
     * no terminal), inverted fee-state gate.
     *
     * <p>GATED: mandated return (dispute != null), ACCEPTED, the seller owes a fee
     * (sellerOwesReturnFee), feeSentAt IS NOT NULL (the seller has actually sent —
     * the inverse of reportFeeStall's feeSentAt == null), and feeConfirmedAt IS
     * NULL (the buyer hasn't confirmed). The feeSentAt != null gate is the fairness
     * mirror: a seller can only report buyer-won't-confirm once they've genuinely
     * sent, exactly as the buyer can only report seller-won't-send while it's
     * unsent. Seller-only. One report per return (idempotent on its OWN field —
     * feeNotConfirmedReportedAt, NOT feeStallReportedAt: the two are mutually
     * exclusive sub-states and each guard reads only its own field, so a spent
     * fee-stall report can't block this one).
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest reportFeeNotConfirmed(Long returnId, User seller, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException(
                    "Only the seller can report that the buyer hasn't confirmed the return fee.");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can have a fee-confirm report.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "A fee-confirm report can only be made while the return is ACCEPTED (you've sent "
                            + "the fee but the buyer hasn't confirmed it). Current: " + rr.getStatus());
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee, so there is no fee confirmation to wait on.");
        }
        if (rr.getFeeSentAt() == null) {
            throw new InvalidStateException(
                    "You haven't marked the return fee as sent yet — there is nothing for the buyer "
                            + "to confirm. Send the fee and mark it sent first.");
        }
        if (rr.getFeeConfirmedAt() != null) {
            throw new InvalidStateException(
                    "The buyer has already confirmed the return fee — there is nothing to report.");
        }
        if (rr.getFeeNotConfirmedReportedAt() != null) {
            throw new InvalidStateException(
                    "A fee-confirm report has already been made for this return.");
        }

        rr.setFeeNotConfirmedReportedAt(Instant.now());
        if (note != null && !note.isBlank()) {
            rr.setFeeNotConfirmedNote(note.trim());
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Seller reported buyer-won't-confirm-fee on mandated return: returnId={}, txId={}, "
                + "sellerId={}", returnId, tx.getId(), seller.getId());

        // Buyer prompt — names what unblocks the return (confirm the fee they were
        // sent) so they can self-cure before an admin intervenes. No deadline or
        // consequence: Option B arms no automatic terminal, so promising one would
        // be false.
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Action Needed — Confirm the Return Shipping Fee",
                "The seller reports they've sent you the return shipping fee for \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + ") but it hasn't been "
                        + "confirmed yet. If you've received it, please confirm receipt so you can ship "
                        + "the item back. If you haven't received it, check with the seller. An admin "
                        + "has been notified.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser,
                    "Fee-Confirm Report on Mandated Return",
                    "The seller reports the buyer hasn't confirmed the return shipping fee on "
                            + "transaction ID: " + tx.getId() + " (\"" + tx.getItemTitle() + "\") — the seller "
                            + "marked it sent but the buyer hasn't confirmed, so the return can't "
                            + "progress. No automatic action follows; review and intervene if warranted "
                            + "(Return ID: " + rr.getId() + ").");
        }

        return saved;
    }

    /**
     * Fee-amount dispute (fee-shortfall stuck-state fix) — the BUYER reports that
     * the amount that actually arrived doesn't match the agreed fee the seller
     * marked sent. The buyer's voice in the feeSentAt != null, feeConfirmedAt ==
     * null window, where previously they had only "confirm" — which they can't
     * honestly press if the amount is short or absent. Closes the dead-end where
     * a seller marks the fee sent, transfers less than agreed, and the buyer is
     * stuck (can't confirm a false amount, couldn't report) while the seller can
     * file feeNotConfirmedReportedAt against them.
     *
     * <p>GENUINELY COEXISTS with reportFeeNotConfirmed — unlike the
     * feeStall/feeNotConfirmed pair (mutually exclusive sub-states), the seller's
     * "buyer won't confirm" and the buyer's "the amount is wrong" are both true at
     * once in the contested stuck-state; that simultaneity IS the contention the
     * admin weighs, so both must persist. Writes its OWN field
     * (feeAmountDisputedReportedAt); the idempotence guard reads only it. Does NOT
     * require the seller's report to exist — the buyer may flag a short transfer
     * immediately, before the seller files anything.
     *
     * <p>GATED: mandated return (dispute != null), ACCEPTED, the seller owes a fee
     * (sellerOwesReturnFee), feeSentAt IS NOT NULL (there is a marked-sent transfer
     * to dispute the amount of), and feeConfirmedAt IS NULL (the buyer hasn't
     * confirmed — confirming asserts the amount was right, so it would be
     * incoherent to confirm AND dispute). Buyer-only. One report per return
     * (idempotent on its own field).
     *
     * <p>Lighter mechanism (Option B): an admin-attention trigger only — no
     * response window, no contest, no terminal. The shortfall is irreducibly
     * testimonial (no sent-amount captured, no payment rail), so an admin weighs
     * it on evidence; the copy promises no automatic consequence.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest reportFeeAmountDisputed(Long returnId, User buyer, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException(
                    "Only the buyer can report that the return fee amount doesn't match.");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can have a fee-amount dispute.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "A fee-amount dispute can only be made while the return is ACCEPTED (the seller "
                            + "marked the fee sent but you haven't confirmed it). Current: " + rr.getStatus());
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee, so there is no fee amount to dispute.");
        }
        if (rr.getFeeSentAt() == null) {
            throw new InvalidStateException(
                    "The seller hasn't marked the return fee as sent yet — there is no transfer to "
                            + "dispute. If they're stalling, report that instead.");
        }
        if (rr.getFeeConfirmedAt() != null) {
            throw new InvalidStateException(
                    "You've already confirmed the return fee — there is no amount left to dispute.");
        }
        if (rr.getFeeAmountDisputedReportedAt() != null) {
            throw new InvalidStateException(
                    "A fee-amount dispute has already been made for this return.");
        }

        rr.setFeeAmountDisputedReportedAt(Instant.now());
        if (note != null && !note.isBlank()) {
            rr.setFeeAmountDisputedNote(note.trim());
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Buyer reported fee-amount-dispute on mandated return: returnId={}, txId={}, "
                + "buyerId={}", returnId, tx.getId(), buyer.getId());

        // Seller prompt — names the discrepancy so they can self-cure (send the
        // balance, or re-transfer) before an admin intervenes. No deadline or
        // consequence: Option B arms no automatic terminal, so promising one would
        // be false.
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Action Needed — Return Fee Amount Disputed",
                "The buyer reports that the return shipping fee you marked sent for \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + ") doesn't match what "
                        + "reached them. Check the transfer and send any balance owed, or sort it out "
                        + "with the buyer so they can confirm and ship the item back. An admin has been "
                        + "notified.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser,
                    "Fee-Amount Dispute on Mandated Return",
                    "The buyer reports the return shipping fee that the seller marked sent on "
                            + "transaction ID: " + tx.getId() + " (\"" + tx.getItemTitle() + "\") doesn't match "
                            + "the amount that arrived. The seller marked it sent; the buyer disputes the "
                            + "amount, so the return can't progress. No automatic action follows; review "
                            + "and intervene if warranted (Return ID: " + rr.getId() + ").");
        }

        return saved;
    }

    /**
     * Stage 2c hardening — the SELLER contests a buyer's seller-never-accepted
     * report (asserts they did/will provide the address, or that the buyer is the
     * blocker). This is the ROUTE SWITCH, not a gate-off: setting
     * sellerAcceptContestedAt moves keep-both from its Route-1 (willful-silence,
     * elapse-eligible) path to its Route-2 (admin-adjudicated) path. The admin can
     * still reach keep-both if the contest is meritless, OR let the return proceed
     * normally if the seller is believed — contest buys a HEARING, not a veto.
     * Mirrors Dispute.reJudgmentOpenedAt switching resolve()'s gate rather than
     * locking it.
     *
     * <p>Gated to a mandated return (dispute != null) in REQUESTED with a report
     * pending. Seller-only. One contest per return (idempotence).
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest contestNeverAccepted(Long returnId, User seller, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException(
                    "Only the seller can contest a never-accepted report.");
        }
        if (rr.getStatus() != ReturnStatus.REQUESTED) {
            throw new InvalidStateException(
                    "A never-accepted report can only be contested while the return is REQUESTED. "
                            + "Current: " + rr.getStatus());
        }
        if (rr.getSellerNeverAcceptedReportedAt() == null) {
            throw new InvalidStateException(
                    "There is no seller-never-accepted report to contest on this return.");
        }
        if (rr.getSellerAcceptContestedAt() != null) {
            throw new InvalidStateException(
                    "You have already contested this report — an admin will review it.");
        }

        rr.setSellerAcceptContestedAt(Instant.now());
        if (note != null && !note.isBlank()) {
            // Reuse the never-accepted note slot for the seller's contest text only
            // if the buyer left none; otherwise keep the buyer's report note intact
            // and let the contest text ride in the admin notification. (Audit: the
            // buyer's report note is the write-once record; we don't overwrite it.)
            if (rr.getSellerNeverAcceptedNote() == null) {
                rr.setSellerNeverAcceptedNote("Seller contest: " + note.trim());
            }
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Seller contested never-accepted report on mandated return: returnId={}, txId={}, "
                + "sellerId={}", returnId, tx.getId(), seller.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Your Return Report Is Contested",
                "The seller has contested your report on the return of \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + "). An admin will review both sides and decide. "
                        + "No action is needed from you yet.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser,
                    "Seller Contested a Never-Accepted Report",
                    "The seller contests the buyer's never-accepted report on transaction ID: "
                            + tx.getId() + " (\"" + tx.getItemTitle() + "\")."
                            + (note != null && !note.isBlank() ? " Seller's note: " + note.trim() : "")
                            + " Review and either rule a seller forfeiture or let the return proceed "
                            + "(Return ID: " + rr.getId() + ").");
        }

        return saved;
    }

    /**
     * Stage 2c hardening — admin rules that the seller forfeited by never
     * accepting the mandated return: escrow is REFUNDED to the buyer AND the buyer
     * keeps the item (status → SELLER_FORFEITED). The system's only punitive,
     * non-zero-sum terminal — the seller loses item value AND the sale price for
     * stonewalling return logistics. Inverts adminVoidReturnForNonPerformance
     * (which releases to the seller and voids the return); same shape, opposite
     * money direction and opposite-party penalty.
     *
     * <p>TWO ROUTES reach this lever; sellerAcceptContestedAt is a ROUTE
     * DISCRIMINATOR, never a permanent gate-off:
     *   • Route 1 — willful silence (elapse-eligible): a report exists, the seller
     *     did NOT contest, and the response window has elapsed. The penalty rests
     *     on established willful non-response.
     *   • Route 2 — contested (admin-adjudicated): a report exists and the seller
     *     contested; the admin has weighed both sides and found the contest
     *     meritless. The deadline is moot on this route (the seller responded).
     *
     * <p>Pin #1 — the template's "elapsed" boolean is a best-effort visibility
     * hint computed at render; this method RE-VALIDATES now > deadline at action
     * time on the silence route, so a lever rendered a hair early can't fire
     * before the window truly elapses. The template gate is UX; this re-check is
     * truth (defense-in-depth, same as the markShipped cost guard).
     *
     * <p>Gated to a mandated return (dispute != null) in REQUESTED. Admin-only,
     * mandatory note. Singular reachability: REQUESTED + a never-accepted report
     * is the only path to "buyer keeps item + refund" (escrow flips HELD→REFUNDED
     * with the item still at the buyer) — no other lever reaches that end-state.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest adminKeepBothForSellerNonAcceptance(Long returnId, User admin, String note) {
        requireAdminRole(admin, "rule a seller forfeiture");
        if (note == null || note.isBlank()) {
            throw new EntityValidationException(
                    "A note is required when ruling a seller forfeiture — record why the seller is "
                            + "treated as having refused to accept the return.");
        }
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can be ruled a seller forfeiture.");
        }
        if (rr.getStatus() != ReturnStatus.REQUESTED) {
            throw new InvalidStateException(
                    "A seller forfeiture can only be ruled while the return is REQUESTED (the "
                            + "seller never provided a return address). Current: " + rr.getStatus());
        }
        if (rr.getSellerNeverAcceptedReportedAt() == null) {
            throw new InvalidStateException(
                    "This return can't be ruled a seller forfeiture — no seller-never-accepted "
                            + "report has been made. The buyer must report first.");
        }
        // Two-route gate. Route 2 (contested) — admin adjudicates now, deadline
        // moot. Route 1 (silent) — RE-VALIDATE the window has elapsed at action
        // time (pin #1), independent of whatever the template rendered.
        if (rr.getSellerAcceptContestedAt() == null) {
            Instant deadline = rr.getSellerAcceptResponseDeadline();
            if (deadline != null && Instant.now().isBefore(deadline)) {
                throw new InvalidStateException(
                        "The seller's response window hasn't elapsed yet — they have until "
                                + deadline + " to accept or contest. It can't be ruled a forfeiture "
                                + "before then.");
            }
        }

        Instant now = Instant.now();

        rr.setStatus(ReturnStatus.SELLER_FORFEITED);
        rr.setCompletedAt(now);
        ReturnRequest saved = returnRequestRepository.save(rr);

        // Escrow flip HELD → REFUNDED (same as confirmReceived). The buyer is
        // refunded; the item stays with the buyer (no return obligation discharged)
        // — the punitive non-zero-sum outcome.
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No escrow record for transaction " + tx.getId()));
        escrow.setStatus(EscrowStatus.REFUNDED);
        escrow.setRefundedAt(now);
        escrowRecordRepository.save(escrow);

        // Mandated return reverses the deal: tx → REFUNDED, completedAt set (the
        // terminal-timestamp, same discipline as the other terminal flips).
        tx.setStatus(TransactionStatus.REFUNDED);
        tx.setCompletedAt(now);
        transactionRepository.save(tx);

        refundService.recordRefundFor(tx, tx.getAgreedAmount(),
                "Return " + rr.getId() + " ruled a seller forfeiture (never accepted) — "
                        + "buyer refunded and keeps the item.");

        log.info("Admin ruled seller forfeiture (never accepted) — escrow REFUNDED, tx REFUNDED, "
                        + "buyer keeps item: returnId={}, txId={}, adminId={}",
                returnId, tx.getId(), admin.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Refund Issued — You Keep the Item",
                "An admin has ruled in your favour on the return of \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") because the seller never accepted it. Your "
                        + "refund of NGN " + tx.getAgreedAmount() + " is being processed, and you keep "
                        + "the item. Admin note: " + note.trim());
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Return Ruled a Forfeiture",
                "An admin has ruled that you forfeited the return of \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") because you did not accept it (provide a return "
                        + "address) after the buyer's report. The buyer has been refunded and keeps "
                        + "the item. Admin note: " + note.trim());

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser, "Mandated Return — Seller Forfeiture Ruled",
                    "Mandated return ID: " + rr.getId() + " on transaction ID: " + tx.getId()
                            + " was ruled a seller forfeiture by " + admin.getFullName()
                            + " — buyer refunded and keeps the item. Note: " + note.trim());
        }

        return saved;
    }

    /**
     * Fee never-sent terminal — admin rules the seller forfeited a mandated
     * return by NEVER SENDING the return fee they owed: the buyer reported the
     * stall, the seller-court cure clock ran (pausing whenever the next move
     * was the buyer's) and elapsed with the fee still unsent. SELLER_FORFEITED
     * via the never-sent route (third route; stamps feeNeverSentForfeitureRuledAt),
     * reusing the keep-both mechanics: return terminal + escrow HELD→REFUNDED +
     * tx REFUNDED — the buyer is refunded AND keeps the item.
     *
     * <p>ITEM-LOCATION INVARIANT BY CONSTRUCTION: the ACCEPTED gate plus
     * feeSentAt == null guarantee the item is still with the buyer — markShipped
     * is the only exit to IN_TRANSIT and hard-blocks on feeConfirmedAt for a
     * fee-owed non-PICKUP return, and an unsent fee is necessarily unconfirmed.
     * PICKUP is exempt from that fee gate, so PICKUP is refused here (and owes
     * no fee anyway — mirrors requireContestedFeeState).
     *
     * <p>NO EVIDENCE GATE, unlike contested-fee Ruling B: feeSentAt == null is
     * the SELLER'S OWN record — there is no transfer claim to weigh. The
     * fairness work is the cure machinery instead: report + a seller-court-only
     * window the seller was told about + elapse. Cures that moot this lever
     * without clock bookkeeping: markFeeSent (→ contested track at worst) and
     * cover-accept (sellerOwesReturnFee dissolves).
     *
     * <p>DEFENSE-IN-DEPTH GATE PAIR: the derived court (isFeeStallSellerCourt)
     * AND the running clock (feeStallCureDeadline non-null and elapsed) must
     * BOTH hold at action time. A missed pause touch-point leaves the clock
     * running in buyer-court — the court check refuses; a missed resume leaves
     * it paused in seller-court — the deadline check refuses. Either failure is
     * safe (no forfeiture), never punitive. The template's elapsed boolean is a
     * render hint only; this method is the truth.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest adminRuleFeeNeverSentForfeiture(Long returnId, User admin, String note) {
        requireAdminRole(admin, "rule a never-sent fee forfeiture");
        if (note == null || note.isBlank()) {
            throw new EntityValidationException(
                    "A note is required when ruling a never-sent fee forfeiture — record why the "
                            + "seller is treated as having defaulted on the return fee.");
        }
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can be ruled a never-sent fee forfeiture.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "A never-sent fee forfeiture is only available while the return is ACCEPTED. "
                            + "Current: " + rr.getStatus());
        }
        if (tx.getDeliveryMode() == DeliveryMode.PICKUP) {
            throw new InvalidStateException(
                    "PICKUP returns settle no shipping fee — there is nothing to rule on.");
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee — there is nothing to rule on.");
        }
        if (rr.getFeeSentAt() != null) {
            throw new InvalidStateException(
                    "The seller has marked the fee sent — this belongs to the contested-fee track "
                            + "(rule it settled or rule a fee forfeiture there), not a never-sent "
                            + "stall.");
        }
        if (rr.getFeeStallReportedAt() == null) {
            throw new InvalidStateException(
                    "This return can't be ruled a never-sent forfeiture — no fee-stall report has "
                            + "been made. The buyer must report first, which arms the seller's cure "
                            + "window.");
        }
        if (!isFeeStallSellerCourt(rr)) {
            throw new InvalidStateException(
                    "The next move on the fee is currently the buyer's (a proposal or a cover "
                            + "answer is owed), so the seller isn't stalling right now. The cure "
                            + "clock is paused; it resumes when the matter returns to the seller.");
        }
        if (rr.getFeeStallCureDeadline() == null) {
            throw new InvalidStateException(
                    "The seller's cure clock isn't running — no deadline is armed. A forfeiture "
                            + "can't be ruled on a paused clock.");
        }
        if (Instant.now().isBefore(rr.getFeeStallCureDeadline())) {
            throw new InvalidStateException(
                    "The seller's cure window hasn't elapsed yet — they have until "
                            + rr.getFeeStallCureDeadline() + " to settle the fee. It can't be ruled "
                            + "a forfeiture before then.");
        }

        Instant now = Instant.now();
        rr.setStatus(ReturnStatus.SELLER_FORFEITED);
        rr.setCompletedAt(now);
        rr.setFeeNeverSentForfeitureRuledAt(now);
        rr.setFeeNeverSentForfeitureNote(note.trim());
        ReturnRequest saved = returnRequestRepository.save(rr);

        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No escrow record for transaction " + tx.getId()));
        escrow.setStatus(EscrowStatus.REFUNDED);
        escrow.setRefundedAt(now);
        escrowRecordRepository.save(escrow);

        tx.setStatus(TransactionStatus.REFUNDED);
        tx.setCompletedAt(now);
        transactionRepository.save(tx);

        refundService.recordRefundFor(tx, tx.getAgreedAmount(),
                "Return " + rr.getId() + " ruled a never-sent fee forfeiture — buyer "
                        + "refunded and keeps the item.");

        log.info("Admin ruled never-sent fee forfeiture — escrow REFUNDED, tx REFUNDED, buyer "
                + "keeps item: returnId={}, txId={}, adminId={}", returnId, tx.getId(), admin.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Refund Issued — You Keep the Item",
                "An admin has ruled in your favour on the return of \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") because the seller never sent the "
                        + "return shipping fee they were required to pay, and their window to act "
                        + "elapsed. Your refund of NGN " + tx.getAgreedAmount() + " is being "
                        + "processed, and you keep the item. Admin note: " + note.trim());
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Return Ruled a Forfeiture",
                "An admin has ruled that you forfeited the return of \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") because the return shipping fee "
                        + "you were required to send was never sent, and your window to act elapsed "
                        + "after the buyer's report. The buyer has been refunded and keeps the item. "
                        + "Admin note: " + note.trim());
        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser, "Mandated Return — Never-Sent Fee Forfeiture Ruled",
                    "Return ID: " + rr.getId() + " on transaction ID: " + tx.getId()
                            + " was ruled a never-sent fee forfeiture by " + admin.getFullName()
                            + " — buyer refunded and keeps the item. Note: " + note.trim());
        }
        return saved;
    }

    /**
     * Contested-fee terminal, RULING A — admin rules the return fee SETTLED:
     * having weighed the FEE_TRANSFER_PROOF evidence and both parties' reports,
     * the admin finds the transfer was made in full and the buyer is withholding
     * confirmation. Opens the fee gate exactly as a buyer confirm would — sets
     * feeConfirmedAt (verified: confirmFeeReceived sets ONLY that field, so every
     * existing gate reads through unchanged) — plus the feeSettledByAdminAt/Note
     * audit pair so displays can say "an admin ruled the fee settled" rather than
     * falsely implying the buyer confirmed. If the buyer then refuses to ship,
     * the EXISTING never-shipped → cure → void path takes over; no new machinery.
     *
     * <p>Gated: admin-only, mandatory note, mandated return, ACCEPTED, non-PICKUP
     * (PICKUP settles no fee), seller owes the fee, feeSentAt set, feeConfirmedAt
     * null, and the matter is CONTESTED (a won't-confirm or amount-dispute report
     * exists). Recoverable in substance (the buyer's protections downstream
     * remain), so no evidence-existence gate — unlike Ruling B.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest adminSettleFee(Long returnId, User admin, String note) {
        requireAdminRole(admin, "rule the return fee settled");
        if (note == null || note.isBlank()) {
            throw new EntityValidationException(
                    "A note is required when ruling the fee settled — record what the evidence "
                            + "showed.");
        }
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();
        requireContestedFeeState(rr, tx);

        Instant now = Instant.now();
        rr.setFeeConfirmedAt(now);
        rr.setFeeSettledByAdminAt(now);
        rr.setFeeSettledByAdminNote(note.trim());
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Admin ruled return fee SETTLED: returnId={}, txId={}, adminId={}",
                returnId, tx.getId(), admin.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Return Fee Ruled Settled",
                "An admin has reviewed the contested return fee for \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") and ruled it settled based on the "
                        + "evidence. You can now ship the item back — your refund is released once "
                        + "the seller confirms receipt. If you don't ship, the return may be voided "
                        + "and the refund not issued. Admin note: " + note.trim());
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Return Fee Ruled Settled",
                "An admin has reviewed the contested return fee for \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") and ruled it settled. The buyer can now "
                        + "ship the item back; confirm receipt when it arrives. Admin note: "
                        + note.trim());
        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser, "Contested Return Fee Ruled Settled",
                    "Return ID: " + rr.getId() + " on transaction ID: " + tx.getId()
                            + " — fee ruled settled by " + admin.getFullName() + ".");
        }
        return saved;
    }

    /**
     * Contested-fee terminal, RULING B — admin rules the seller DEFAULTED on the
     * return fee they were ordered to pay: SELLER_FORFEITED via the fee route
     * (buyer keeps item and is refunded). Reuses adminKeepBothForSellerNonAcceptance's
     * verified mechanics (return terminal + escrow HELD→REFUNDED + tx REFUNDED),
     * which carry no REQUESTED-only assumption — escrow is HELD at ACCEPTED too
     * (verified against the void lever's corrected escrow comment).
     *
     * <p>ITEM-LOCATION INVARIANT — what makes keep-both coherent here is NOT
     * "same kind of stonewall" but "the item is still with the buyer," and the
     * ACCEPTED status gate enforces it: markShipped is the only exit to
     * IN_TRANSIT and hard-blocks on feeConfirmedAt == null for fee-owed non-PICKUP
     * returns, so in the contested-fee state the shipped state is structurally
     * unreachable. PICKUP is exempt from that fee gate, so PICKUP is refused
     * here (and the fee gates nothing there anyway).
     *
     * <p>EVIDENCE GATE: irreversible forfeiture on a no-ground-truth money claim
     * must not be adjudicated blind — this ruling is only available when at least
     * one FEE_TRANSFER_PROOF evidence file exists on the return to adjudicate
     * against. (Reads the repository directly; EvidenceService depends on this
     * service, so the reverse would be a bean cycle.)
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest adminRuleFeeForfeiture(Long returnId, User admin, String note) {
        requireAdminRole(admin, "rule a fee forfeiture");
        if (note == null || note.isBlank()) {
            throw new EntityValidationException(
                    "A note is required when ruling a fee forfeiture — record why the seller is "
                            + "treated as having defaulted on the return fee.");
        }
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();
        requireContestedFeeState(rr, tx);
        if (!evidenceFileRepository.existsByReturnRequestIdAndPurpose(
                returnId, EvidencePurpose.FEE_TRANSFER_PROOF)) {
            throw new InvalidStateException(
                    "A fee forfeiture can't be ruled without evidence — no fee-transfer proof has "
                            + "been uploaded on this return. Ask the parties to upload their bank "
                            + "evidence first.");
        }
        // Cure-before-forfeiture gate: the seller must have been formally noticed
        // (consequence named) AND the cure window must have elapsed uncured. The
        // cure is feeConfirmedAt — if it were set, requireContestedFeeState above
        // would already have refused, so reaching here past the deadline means
        // the seller did not cure. Same report-cure-elapse shape as the void and
        // force-complete levers; re-validated at action time (render is UX,
        // service is truth).
        if (rr.getFeeCureNoticeAt() == null) {
            throw new InvalidStateException(
                    "A fee forfeiture can't be ruled yet — issue the final fee notice first, so "
                            + "the seller gets a formal window to settle with the consequence named.");
        }
        if (rr.getFeeCureDeadline() != null && Instant.now().isBefore(rr.getFeeCureDeadline())) {
            throw new InvalidStateException(
                    "The seller's cure window hasn't elapsed yet — they have until "
                            + rr.getFeeCureDeadline() + " to settle the fee. It can't be ruled a "
                            + "forfeiture before then.");
        }

        Instant now = Instant.now();
        rr.setStatus(ReturnStatus.SELLER_FORFEITED);
        rr.setCompletedAt(now);
        rr.setFeeForfeitureRuledAt(now);
        rr.setFeeForfeitureRuledNote(note.trim());
        ReturnRequest saved = returnRequestRepository.save(rr);

        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No escrow record for transaction " + tx.getId()));
        escrow.setStatus(EscrowStatus.REFUNDED);
        escrow.setRefundedAt(now);
        escrowRecordRepository.save(escrow);

        tx.setStatus(TransactionStatus.REFUNDED);
        tx.setCompletedAt(now);
        transactionRepository.save(tx);

        refundService.recordRefundFor(tx, tx.getAgreedAmount(),
                "Return " + rr.getId() + " ruled a fee forfeiture — buyer refunded and "
                        + "keeps the item.");

        log.info("Admin ruled fee forfeiture — escrow REFUNDED, tx REFUNDED, buyer keeps item: "
                + "returnId={}, txId={}, adminId={}", returnId, tx.getId(), admin.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Refund Issued — You Keep the Item",
                "An admin has ruled in your favour on the return of \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") because the seller did not settle the "
                        + "return shipping fee they were required to pay. Your refund of NGN "
                        + tx.getAgreedAmount() + " is being processed, and you keep the item. "
                        + "Admin note: " + note.trim());
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Return Ruled a Forfeiture",
                "An admin has ruled that you forfeited the return of \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") because the return shipping fee you were "
                        + "required to pay was not settled. The buyer has been refunded and keeps the "
                        + "item. Admin note: " + note.trim());
        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser, "Mandated Return — Fee Forfeiture Ruled",
                    "Return ID: " + rr.getId() + " on transaction ID: " + tx.getId()
                            + " was ruled a fee forfeiture by " + admin.getFullName()
                            + " — buyer refunded and keeps the item. Note: " + note.trim());
        }
        return saved;
    }

    /**
     * Contested-fee terminal — admin issues the FINAL FEE NOTICE: a formal order
     * to the seller to settle the contested return fee within the cure window,
     * with the forfeiture consequence named. This is the cure-before-forfeiture
     * step that brings Ruling B in line with the codebase's other irreversible
     * levers (report + chance to cure + elapse). It changes no money state —
     * it starts the clock and tells both parties where they stand. The cure is
     * the observable feeConfirmedAt transition (buyer confirms once made whole,
     * or an admin rules settled), which dissolves the contested state and moots
     * both the notice and the forfeiture.
     *
     * <p>Gated to the same contested-fee state as the rulings. Admin-only.
     * One notice per return (write-once). Note optional (the mechanism speaks
     * for itself; the ruling that may follow carries the mandatory note).
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest adminIssueFeeCureNotice(Long returnId, User admin, String note) {
        requireAdminRole(admin, "issue a fee cure notice");
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();
        requireContestedFeeState(rr, tx);
        if (rr.getFeeCureNoticeAt() != null) {
            throw new InvalidStateException(
                    "A final fee notice has already been issued for this return — the seller has "
                            + "until " + rr.getFeeCureDeadline() + " to settle.");
        }

        Instant now = Instant.now();
        rr.setFeeCureNoticeAt(now);
        rr.setFeeCureDeadline(
                now.plus(EscrowConstants.RETURN_CURE_WINDOW_HOURS, ChronoUnit.HOURS));
        if (note != null && !note.isBlank()) {
            rr.setFeeCureNote(note.trim());
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Admin issued final fee notice: returnId={}, txId={}, deadline={}, adminId={}",
                returnId, tx.getId(), rr.getFeeCureDeadline(), admin.getId());

        // Seller: the party who must act — what cures it, the window, the named
        // consequence. This notice is exactly what makes a later forfeiture fair.
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Final Notice — Settle the Return Fee",
                "An admin has reviewed the contested return fee for \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + "). You have "
                        + EscrowConstants.RETURN_CURE_WINDOW_HOURS + " hours to settle it — send "
                        + "any outstanding balance to the buyer so they can confirm receipt, and "
                        + "upload your transfer evidence. If the fee remains unsettled when the "
                        + "window ends, an admin may rule a forfeiture: the buyer would be refunded "
                        + "AND keep the item."
                        + (note != null && !note.isBlank() ? " Admin note: " + note.trim() : ""));
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Return Fee — Final Notice Issued",
                "An admin has given the seller a final window to settle the contested return fee "
                        + "for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                        + "). If they make you whole, confirm the fee so you can ship the item "
                        + "back. If it stays unsettled, an admin may rule in your favour.");
        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser, "Final Fee Notice Issued",
                    "Return ID: " + rr.getId() + " on transaction ID: " + tx.getId()
                            + " — final fee notice issued by " + admin.getFullName()
                            + "; seller has until " + rr.getFeeCureDeadline() + " to settle.");
        }
        return saved;
    }

    /**
     * Shared gate for the two contested-fee rulings: mandated return, ACCEPTED,
     * non-PICKUP, seller owes the fee, fee marked sent but unconfirmed, and at
     * least one contested-fee report exists. A never-sent stall (feeSentAt null)
     * is deliberately excluded — that is non-performance with nothing to prove,
     * a different lever.
     */
    private void requireContestedFeeState(ReturnRequest rr, Transaction tx) {
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can have a contested-fee ruling.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "A contested-fee ruling is only available while the return is ACCEPTED. "
                            + "Current: " + rr.getStatus());
        }
        if (tx.getDeliveryMode() == DeliveryMode.PICKUP) {
            throw new InvalidStateException(
                    "PICKUP returns settle no shipping fee — there is nothing to rule on.");
        }
        if (!sellerOwesReturnFee(rr)) {
            throw new InvalidStateException(
                    "This return has no seller-paid fee — there is nothing to rule on.");
        }
        if (rr.getFeeSentAt() == null) {
            throw new InvalidStateException(
                    "The seller hasn't marked the fee sent — this is a fee stall (non-performance), "
                            + "not a contested transfer.");
        }
        if (rr.getFeeConfirmedAt() != null) {
            throw new InvalidStateException(
                    "The fee is already settled — there is nothing to rule on.");
        }
        if (rr.getFeeNotConfirmedReportedAt() == null
                && rr.getFeeAmountDisputedReportedAt() == null) {
            throw new InvalidStateException(
                    "The fee isn't contested — neither party has filed a fee report.");
        }
    }

    /**
     * Admin voids a stalled mandated return for buyer non-performance — the
     * buyer was ordered to return the item to receive their refund, but the
     * system has no record they shipped (the return never left ACCEPTED). The
     * mandated return is voided, escrow STAYS released to the seller, and the
     * transaction STAYS COMPLETED — the buyer forfeits the refund by not
     * performing the precondition of their own remedy.
     *
     * <p>Gated to a mandated return (dispute != null) in ACCEPTED — the state
     * that means "seller gave their address, buyer never recorded a shipment."
     * Admin-only.
     *
     * <p>IMPORTANT — this is a JUDGMENT on ambiguous evidence, not a clean fact.
     * ACCEPTED means "no shipment recorded," NOT "definitely never shipped":
     * markShipped is a manual buyer action decoupled from physical shipping, so
     * a buyer could have shipped and simply not clicked mark-shipped. Voiding a
     * buyer who actually performed but didn't record it is a wrong and costly
     * call. The mandatory admin note exists precisely to make the "treating this
     * as non-performance" assertion explicit and auditable. This stays a
     * unilateral lever (not a process path) because nothing is CONTESTED — the
     * buyer is silent — but silence on ambiguous evidence is recorded, the way
     * obs-19 records resolution-on-silence.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest adminVoidReturnForNonPerformance(Long returnId, User admin, String note) {
        requireAdminRole(admin, "void a return");
        if (note == null || note.isBlank()) {
            throw new EntityValidationException(
                    "A note is required when voiding a return for non-performance — record why "
                            + "this is being treated as the buyer failing to return the item.");
        }
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can be voided by an admin.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "A return can only be voided for non-performance while it is ACCEPTED (the "
                            + "buyer was due to ship but no shipment is recorded). Current: "
                            + rr.getStatus());
        }

        // Stage 1b cure-window gate. Pre-redesign this lever fired on admin
        // discretion alone; now it requires (1) a non-performance report exists,
        // and (2) the buyer's cure window has elapsed since it. The cure is the
        // markShipped transition — if the buyer shipped, the return left ACCEPTED
        // and the status check above already failed, so reaching here means the
        // cure did NOT happen. These two together enforce "reported AND given a
        // chance to cure AND didn't" before forfeiture. The mandatory admin note
        // (checked at method entry) still records the judgment on ambiguous
        // evidence — the cure window narrows the ambiguity but doesn't erase it.
        if (rr.getNonPerformanceReportedAt() == null) {
            throw new InvalidStateException(
                    "This return can't be voided for non-performance — no buyer-never-shipped "
                            + "report has been made. The seller must report first, which starts the "
                            + "buyer's cure window.");
        }
        // Inverse-direction fairness guard (fee never-sent stage). The buyer's
        // ONLY cure for a never-shipped report is markShipped — which hard-blocks
        // on exactly the conjunction below (non-PICKUP, seller-owed fee,
        // unconfirmed). While it holds, the buyer CANNOT cure no matter how much
        // time passes, so voiding would forfeit their refund for a stall the
        // seller's own unsettled fee is causing. Legitimate reports can't reach
        // this state (the report UI is hidden while the fee blocks shipping, and
        // neither feeConfirmedAt nor a cover-acceptance ever regresses), so this
        // only ever refuses a crafted-POST report — the same defense class as
        // the markShipped cost guard.
        if (tx.getDeliveryMode() != DeliveryMode.PICKUP
                && sellerOwesReturnFee(rr)
                && rr.getFeeConfirmedAt() == null) {
            throw new InvalidStateException(
                    "This return can't be voided — the buyer's shipping is blocked by the "
                            + "unsettled seller-owed return fee, so failing to ship is not their "
                            + "non-performance. Resolve the fee first.");
        }
        Instant cureDeadline = rr.getNonPerformanceReportedAt()
                .plus(EscrowConstants.RETURN_CURE_WINDOW_HOURS, ChronoUnit.HOURS);
        if (Instant.now().isBefore(cureDeadline)) {
            throw new InvalidStateException(
                    "The buyer's cure window hasn't elapsed yet — they have until " + cureDeadline
                            + " to ship the return. It can't be voided before then.");
        }

        // Escrow + tx flip. CORRECTION (verified against DisputeService.resolve's
        // FAVOUR_BUYER+requireReturn branch and SQL on a live void): a mandated
        // return from a buyer's-favour dispute leaves escrow HELD and tx at its
        // forward state (DISPATCHED/DELIVERED) — the resolution froze the money
        // pending the item's return; it was NEVER "already RELEASED." So voiding
        // for non-performance must ACTIVELY flip escrow HELD→RELEASED and complete
        // the transaction: the buyer forfeited the refund by not returning the
        // item, so the deal stands and the money the dispute held is released to
        // the seller. This mirrors the FAVOUR_SELLER_BAD_RETURN case in
        // DisputeService (escrow HELD→RELEASED, tx→COMPLETED) — the same
        // buyer-forfeits end-state, reached via the void lever instead of
        // re-judgment. The return itself is marked VOIDED (terminal).
        Instant now = Instant.now();

        rr.setStatus(ReturnStatus.VOIDED);
        rr.setCompletedAt(now);
        ReturnRequest saved = returnRequestRepository.save(rr);

        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No escrow record for transaction " + tx.getId()));
        escrow.setStatus(EscrowStatus.RELEASED);
        escrow.setReleasedAt(now);
        escrowRecordRepository.save(escrow);

        tx.setStatus(TransactionStatus.COMPLETED);
        tx.setCompletedAt(now);
        transactionRepository.save(tx);

        log.info("Admin voided mandated return for non-performance — escrow RELEASED, tx "
                        + "COMPLETED: returnId={}, txId={}, adminId={}",
                returnId, tx.getId(), admin.getId());

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Return Voided — Refund Not Issued",
                "Your return for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + ") has been "
                        + "voided by an admin because no shipment of the item was recorded. As the "
                        + "return was a condition of your refund, the refund will not be issued and "
                        + "the transaction stands as completed. Admin note: " + note.trim());
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Return Voided — Funds Released",
                "The return for \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + ") was voided by "
                        + "an admin because the buyer did not ship the item back. The escrow that "
                        + "was held during the dispute has now been released to you and the "
                        + "transaction is complete.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser, "Mandated Return Voided",
                    "Mandated return ID: " + rr.getId() + " on transaction ID: " + tx.getId()
                            + " was voided for non-performance by " + admin.getFullName()
                            + ". Note: " + note.trim());
        }

        return saved;
    }

    /**
     * #16b — the seller reports that the returned item is wrong / not as
     * described, INSTEAD of confirming receipt. This is the contested case #16
     * deliberately excluded from the unilateral levers: the buyer may disagree
     * ("that's what you sent me"), so it routes to admin re-judgment, not a
     * one-button reverse. This method only FLAGS — it sets wrongItemReportedAt
     * and notifies admins; the admin decides whether to re-open the dispute for
     * re-judgment (parties surface, admins hold the actionable controls — the
     * same symmetry as #16's levers and the obs-19 gate).
     *
     * <p>Gated to a mandated return (dispute != null) in IN_TRANSIT — the state
     * where the seller is deciding whether to confirm receipt. Seller-only.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest reportWrongItem(Long returnId, User seller, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can report a wrong returned item.");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can have a wrong-item report.");
        }
        if (rr.getStatus() != ReturnStatus.IN_TRANSIT) {
            throw new InvalidStateException(
                    "A wrong-item report can only be made while the return is IN_TRANSIT. "
                            + "Current: " + rr.getStatus());
        }
        if (rr.getWrongItemReportedAt() != null) {
            throw new InvalidStateException(
                    "A wrong-item report has already been made for this return.");
        }
        // Not-arrived → wrong-item is a SUPERSESSION, not a contradiction (Stage 2c
        // hardening fix). The exclusion is only symmetric at a single instant: "it
        // hasn't arrived" and "it arrived and is wrong" can't both be true NOW. But
        // a return is a process over time — a seller may report not-arrived (true
        // then), the item arrives later, and it's wrong. The earlier not-arrival is
        // stale history, not a live contradiction. So this direction is ALLOWED, and
        // recording wrong-item CLEARS the now-superseded not-arrival assertion (the
        // item demonstrably arrived). The reverse guard in reportReturnNotArrived
        // stays a hard refusal — wrong-item genuinely presupposes arrival, so you
        // can't claim non-arrival after conceding the item is wrong. The exclusion
        // was never actually symmetric; it only looked so under snapshot reasoning.
        // NOTE: any admin-placed delivery hold (returnHoldUntil) is deliberately
        // NOT cleared here — the hold is the admin's lever; they lift it themselves
        // when processing the superseding wrong-item report (the admin notification
        // below surfaces it). Clearing only the stale TRIGGER, not the admin's control.
        boolean supersededNotArrived = rr.getNotArrivedReportedAt() != null;
        if (supersededNotArrived) {
            rr.setNotArrivedReportedAt(null);
            rr.setNotArrivedNote(null);
        }

        rr.setWrongItemReportedAt(Instant.now());
        if (note != null && !note.isBlank()) {
            rr.setWrongItemNote(note.trim());
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        if (supersededNotArrived) {
            log.info("Wrong-item report superseded a prior not-arrived report (item arrived): "
                    + "returnId={}, txId={}", returnId, tx.getId());
        }

        log.info("Seller reported wrong item on mandated return: returnId={}, txId={}, sellerId={}",
                returnId, tx.getId(), seller.getId());

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser,
                    "Wrong-Item Report on Mandated Return",
                    "The seller reports the returned item on transaction ID: " + tx.getId() + " (\""
                            + tx.getItemTitle() + "\") is wrong or not as described. Re-open dispute ID: "
                            + rr.getDispute().getId() + " for re-judgment if warranted.");
        }

        // Notify the BUYER at report-time. The harm being addressed is the silent
        // stall: this report pauses the buyer's refund the instant it's made (the
        // return sits, escrow stays with the seller) BEFORE any admin looks. The
        // buyer has a right to know their refund is frozen and why. This is the
        // first beat of a two-beat sequence — factual and neutral ("reported a
        // problem", "paused while reviewed"), NOT accusatory; if an admin re-opens
        // for re-judgment, reopenForReJudgment's "your response is needed" message
        // is the second beat. Admin-first GATING of escalation is preserved; what
        // is not withheld is the buyer's VISIBILITY of the stall.
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Your Return Is Under Review",
                "The seller has reported a problem with your returned item for \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "). While this is reviewed, "
                        + "your refund is paused. An admin will look into it — if it proceeds, "
                        + "you'll be asked to respond so both sides are heard. No action is needed "
                        + "from you yet.");

        return saved;
    }

    /**
     * Stage 1b — the seller reports that the buyer never shipped the mandated
     * return. This is a NON-PERFORMANCE report (cure-or-elapse), NOT a contested
     * report: the buyer's cure is to ship (markShipped → IN_TRANSIT), which the
     * system already tracks as a state transition — so there is no "respond"
     * step and no response flag (a response-gate would let a stalling buyer
     * veto-by-talking; the cure is the transition itself). This method only
     * RECORDS the report (sets nonPerformanceReportedAt + note) and starts the
     * buyer's cure clock; it does NOT void anything. The void lever
     * (adminVoidReturnForNonPerformance) unlocks only once the cure window has
     * elapsed without the buyer shipping — and even then it's an admin judgment
     * with a mandatory note (the evidence is ambiguous: ACCEPTED means "no
     * shipment recorded," not "definitely never shipped").
     *
     * <p>Gated to a mandated return (dispute != null) in ACCEPTED — the state
     * meaning "seller gave their address, buyer hasn't recorded a shipment."
     * Seller-only. One report per return (idempotence guard).
     *
     * <p>The buyer is notified with the CURE PROMPT — the harm being addressed
     * is a SILENT forfeiture: if the window elapses and the return is voided,
     * the buyer permanently loses their refund. They must know the clock is
     * running and what cures it. (Same honesty-to-the-affected-party principle
     * as the wrong-item buyer-visibility notification.) Admins are notified too.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest reportBuyerNeverShipped(Long returnId, User seller, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException(
                    "Only the seller can report that the buyer never shipped the return.");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can have a non-performance report.");
        }
        if (rr.getStatus() != ReturnStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "A buyer-never-shipped report can only be made while the return is ACCEPTED "
                            + "(the buyer was due to ship but no shipment is recorded). Current: "
                            + rr.getStatus());
        }
        if (rr.getNonPerformanceReportedAt() != null) {
            throw new InvalidStateException(
                    "A non-performance report has already been made for this return.");
        }

        rr.setNonPerformanceReportedAt(Instant.now());
        if (note != null && !note.isBlank()) {
            rr.setNonPerformanceReportNote(note.trim());
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Seller reported buyer-never-shipped on mandated return: returnId={}, txId={}, "
                + "sellerId={}", returnId, tx.getId(), seller.getId());

        // Buyer cure prompt — the affected party must know the clock is running
        // and what cures it (shipping). Silent forfeiture is the harm.
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Action Needed — Ship Your Return",
                "The seller reports they haven't received a shipment for your return of \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "). To receive your refund you "
                        + "must ship the item back and mark it shipped within "
                        + EscrowConstants.RETURN_CURE_WINDOW_HOURS + " hours. If you've already "
                        + "shipped it, mark it shipped now so this is recorded — otherwise the "
                        + "return may be voided and the refund not issued.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser,
                    "Buyer-Never-Shipped Report on Mandated Return",
                    "The seller reports the buyer never shipped the return on transaction ID: "
                            + tx.getId() + " (\"" + tx.getItemTitle() + "\"). The buyer has "
                            + EscrowConstants.RETURN_CURE_WINDOW_HOURS + "h to ship; after that the "
                            + "return may be voided for non-performance (Return ID: " + rr.getId() + ").");
        }

        return saved;
    }

    /**
     * Stage 2 — the buyer reports that the seller won't confirm receipt of the
     * mandated return. The IN_TRANSIT mirror of reportBuyerNeverShipped: there,
     * the seller reports the buyer's ACCEPTED-state non-performance (never
     * shipped); here, the buyer reports the seller's IN_TRANSIT-state
     * non-performance (item shipped and arrived-or-arriving, seller sitting on
     * it without confirming, so the buyer's refund is frozen). Same
     * NON-PERFORMANCE shape: the seller's cure is to confirm receipt
     * (confirmReceived → COMPLETED), which is a state transition the system
     * already tracks — so there is no "respond" step and no response flag (a
     * response-gate would let a stalling seller veto-by-talking; the cure IS the
     * confirmation). This method only RECORDS the report (sets
     * sellerWontConfirmReportedAt + note) and starts the seller's cure clock; it
     * does NOT complete anything. The force-complete lever
     * (adminForceCompleteReturn) unlocks only once the cure window has elapsed
     * without the seller confirming.
     *
     * <p>Writes its OWN field (sellerWontConfirmReportedAt), distinct from
     * reportBuyerNeverShipped's nonPerformanceReportedAt — see the two-slot
     * rationale on ReturnRequest. The two assertions can legitimately coexist on
     * one return (cure-then-stall: seller reports never-shipped at ACCEPTED →
     * buyer cures by shipping → IN_TRANSIT → seller now sits → buyer reports
     * won't-confirm), so each persists in its own slot and the idempotence guard
     * below checks only THIS field — the seller's spent ACCEPTED report is inert
     * here and cannot block the buyer's legitimate IN_TRANSIT report.
     *
     * <p>Also refuses when a wrong-item report is pending (wrongItemReportedAt
     * set): that's a CONTESTED matter heading to re-judgment, not a seller who
     * is merely silent — a won't-confirm non-performance report would be
     * incoherent on top of an active objection. Mirrors how force-complete
     * refuses on a pending wrong-item report.
     *
     * <p>Gated to a mandated return (dispute != null) in IN_TRANSIT. Buyer-only.
     * One report per return (own-field idempotence guard).
     *
     * <p>The SELLER is notified with the CURE PROMPT naming the consequence —
     * the harm is a silent stall freezing the buyer's refund; the seller must
     * know the clock is running, what cures it (confirm receipt), and that
     * inaction lets an admin release the refund without their confirmation.
     * (Same honesty-to-the-party-who-must-act principle as Stage 1b's buyer cure
     * prompt.) Admins are notified too.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest reportSellerWontConfirm(Long returnId, User buyer, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException(
                    "Only the buyer can report that the seller won't confirm the return.");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can have a non-performance report.");
        }
        if (rr.getStatus() != ReturnStatus.IN_TRANSIT) {
            throw new InvalidStateException(
                    "A seller-won't-confirm report can only be made while the return is "
                            + "IN_TRANSIT (the item is on its way back and the seller has not "
                            + "confirmed receipt). Current: " + rr.getStatus());
        }
        if (rr.getWrongItemReportedAt() != null) {
            throw new InvalidStateException(
                    "The seller has reported a problem with the returned item, which is under "
                            + "review as a contested matter — it can't also be reported as "
                            + "won't-confirm. An admin will decide the outcome.");
        }
        if (rr.getSellerWontConfirmReportedAt() != null) {
            throw new InvalidStateException(
                    "A seller-won't-confirm report has already been made for this return.");
        }

        // Stage 2c: stamp the write-once report audit AND set the mutable cure
        // deadline from the SAME instant. The deadline is a first-class persisted
        // field (= reportedAt + RETURN_CURE_WINDOW_HOURS) — the single source the
        // force-complete gate and the seller countdown both read; a hold-lift can
        // later restart it fresh without touching the write-once reportedAt audit.
        Instant reportNow = Instant.now();
        rr.setSellerWontConfirmReportedAt(reportNow);
        rr.setSellerWontConfirmCureDeadline(
                reportNow.plus(EscrowConstants.RETURN_CURE_WINDOW_HOURS, ChronoUnit.HOURS));
        if (note != null && !note.isBlank()) {
            rr.setSellerWontConfirmReportNote(note.trim());
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Buyer reported seller-won't-confirm on mandated return: returnId={}, txId={}, "
                + "buyerId={}", returnId, tx.getId(), buyer.getId());

        // Seller cure prompt — the party who must act needs to know the clock is
        // running, what cures it (confirm receipt), and the consequence of
        // inaction (admin force-complete, refund released without their confirm).
        // Silent stall freezing the buyer's refund is the harm.
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Action Needed — Confirm Receipt of the Return",
                "The buyer reports they've shipped the return for \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") and that you haven't confirmed receipt. Confirm "
                        + "receipt within " + EscrowConstants.RETURN_CURE_WINDOW_HOURS + " hours to "
                        + "complete the return normally. If you don't, an admin may treat the item "
                        + "as received and release the buyer's refund without your confirmation.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser,
                    "Seller-Won't-Confirm Report on Mandated Return",
                    "The buyer reports the seller won't confirm receipt of the return on "
                            + "transaction ID: " + tx.getId() + " (\"" + tx.getItemTitle() + "\"). The "
                            + "seller has " + EscrowConstants.RETURN_CURE_WINDOW_HOURS + "h to "
                            + "confirm; after that the return may be force-completed and the "
                            + "buyer's refund released (Return ID: " + rr.getId() + ").");
        }

        return saved;
    }

    /**
     * Stage 2c hardening — the seller reports that the returned item HASN'T
     * REACHED THEM (courier delay), the proactive complement to the buyer's
     * seller-won't-confirm report. This is the TRIGGER that unlocks the admin
     * delivery-hold lever: the hold closes the hole where a won't-confirm cure
     * clock elapses and an admin force-completes a seller who never received the
     * item — and only the seller can signal non-arrival (the buyer's
     * sellerWontConfirmReportedAt asserts the OPPOSITE: "you have it"). The two
     * coexist write-once and that contradiction is exactly what an admin weighs
     * (force-complete vs hold). This method only RECORDS the report and notifies;
     * it does NOT place a hold — the seller's assertion UNLOCKS the admin lever,
     * the admin still decides (parties surface, admins hold the controls).
     *
     * <p>BIDIRECTIONALLY mutually exclusive with wrong-item: wrong-item
     * presupposes arrival, so the two contradict. Refuses if wrongItemReportedAt
     * is set; reportWrongItem refuses if this is set (the reverse half). NOT
     * mutually exclusive with sellerWontConfirmReportedAt — that coexistence is
     * the core contention the hold mediates. One report per return (idempotence).
     *
     * <p>Gated to a mandated return (dispute != null) in IN_TRANSIT — the only
     * state with something shipped that could fail to arrive. Seller-only.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest reportReturnNotArrived(Long returnId, User seller, String note) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException(
                    "Only the seller can report that the returned item hasn't arrived.");
        }
        if (rr.getDispute() == null) {
            throw new InvalidStateException(
                    "Only a dispute-mandated return can have a not-arrived report.");
        }
        if (rr.getStatus() != ReturnStatus.IN_TRANSIT) {
            throw new InvalidStateException(
                    "A not-arrived report can only be made while the return is IN_TRANSIT (the "
                            + "item is on its way back). Current: " + rr.getStatus());
        }
        // Bidirectional mutual-exclusion with wrong-item (the forward half).
        if (rr.getWrongItemReportedAt() != null) {
            throw new InvalidStateException(
                    "You reported the returned item is wrong or not as described — that means it "
                            + "arrived, so you can't also report it as not arrived.");
        }
        if (rr.getNotArrivedReportedAt() != null) {
            throw new InvalidStateException(
                    "A not-arrived report has already been made for this return.");
        }

        rr.setNotArrivedReportedAt(Instant.now());
        if (note != null && !note.isBlank()) {
            rr.setNotArrivedNote(note.trim());
        }
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Seller reported return-not-arrived on mandated return: returnId={}, txId={}, "
                + "sellerId={}", returnId, tx.getId(), seller.getId());

        // Buyer visibility — factual and neutral. The seller asserting non-arrival
        // is the counter to any won't-confirm report the buyer may have filed; the
        // buyer should know an admin may allow extra delivery time before any
        // refund is released.
        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Return Delivery Update",
                "The seller reports the returned item for \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") hasn't reached them yet. An admin may allow "
                        + "extra time for the courier before any refund decision is made. No action "
                        + "is needed from you.");

        for (User adminUser : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppNotification(
                    adminUser,
                    "Return-Not-Arrived Report on Mandated Return",
                    "The seller reports the returned item on transaction ID: " + tx.getId() + " (\""
                            + tx.getItemTitle() + "\") hasn't arrived (possible courier delay). You can "
                            + "place the return on a delivery hold to allow extra time before "
                            + "force-completing (Return ID: " + rr.getId() + ").");
        }

        return saved;
    }

    // ── Manual escalation ──────────────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public ReturnRequest escalateReturn(Long returnId, User actor) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();

        boolean isBuyer = tx.getBuyer().getId().equals(actor.getId());
        boolean isSeller = tx.getSeller().getId().equals(actor.getId());
        if (!isBuyer && !isSeller) {
            throw new AccessDeniedException(
                    "Only the buyer or seller can escalate a return");
        }
        if (rr.getDispute() != null) {
            throw new InvalidStateException(
                    "This return came from a resolved dispute and cannot be escalated again.");
        }
        if (rr.getStatus() != ReturnStatus.REQUESTED) {
            throw new InvalidStateException(
                    "Return can only be escalated from REQUESTED state. Current: "
                            + rr.getStatus());
        }

        rr.setStatus(ReturnStatus.ESCALATED);
        rr.setRespondedAt(Instant.now());
        ReturnRequest saved = returnRequestRepository.save(rr);

        log.info("Return manually escalated: returnId={}, by={}", returnId, actor.getId());

        disputeService.createDisputeForEscalatedReturn(
                tx.getId(), actor,
                "Return ID: " + returnId + " was manually escalated by the "
                        + (isBuyer ? "buyer" : "seller") + ".");
        notifyEscalation(tx, "the " + (isBuyer ? "buyer" : "seller")
                + " escalated the return for admin review");

        return saved;
    }


    // ── Scheduled deadlock monitor ─────────────────────────────────────

    /**
     * Runs every {@link EscrowConstants#MONITOR_INTERVAL_MS}. Finds
     * REQUESTED returns where the seller hasn't responded within
     * SELLER_DEADLINE_HOURS and auto-escalates them. Each escalation
     * runs in its own @Transactional boundary via self-injection.
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 90000)
    public void runReturnDeadlockMonitor() {
        Instant deadline = Instant.now()
                .minus(EscrowConstants.SELLER_DEADLINE_HOURS, ChronoUnit.HOURS);

        List<Long> overdueIds = returnRequestRepository.findByStatus(ReturnStatus.REQUESTED)
                .stream()
                .filter(r -> r.getDispute() == null)   // skip dispute-mandated returns
                .filter(r -> r.getCreatedAt().isBefore(deadline))
                .map(ReturnRequest::getId)
                .toList();

        log.info("Return deadlock monitor: {} overdue REQUESTED return(s) to escalate",
                overdueIds.size());

        for (Long returnId : overdueIds) {
            try {
                self.autoEscalateOnDeadlock(returnId);
            } catch (Exception e) {
                log.error("Failed to auto-escalate return {}: {}",
                        returnId, e.getMessage(), e);
            }
        }
    }

    /**
     * Increment the return collection code's wrong-guess counter in its OWN
     * transaction, so the count survives the rollback that the calling
     * transaction takes when confirmReceived throws on a wrong code. Must be
     * invoked via the @Lazy self proxy (self.increment...), never this.: a
     * direct same-class call bypasses the proxy, the REQUIRES_NEW is ignored,
     * the increment joins the doomed transaction, and the counter never rises.
     * Return-leg analogue of ManualDeliveryService.incrementFailedAttempts.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void incrementReturnCodeFailedAttempts(Long returnId) {
        ReturnRequest rr = returnRequestRepository.findById(returnId)
                .orElseThrow(() -> new EntityValidationException(
                        "Return not found: " + returnId));
        int current = rr.getReturnCodeFailedAttempts() == null
                ? 0 : rr.getReturnCodeFailedAttempts();
        rr.setReturnCodeFailedAttempts(current + 1);
        returnRequestRepository.save(rr);
        log.warn("Invalid return collection code attempt: returnId={}, failedAttempts={}",
                returnId, current + 1);
    }

    /**
     * Public so it can be invoked via the @Lazy self proxy from the
     * scheduled monitor — gives each escalation its own transaction.
     */
    @Transactional(rollbackFor = Exception.class)
    public void autoEscalateOnDeadlock(Long returnId) {
        ReturnRequest rr = returnRequestRepository.findById(returnId)
                .orElseThrow(() -> new EntityValidationException(
                        "Return not found: " + returnId));
        if (rr.getStatus() != ReturnStatus.REQUESTED) {
            return;  // already moved on
        }
        rr.setStatus(ReturnStatus.ESCALATED);
        rr.setRespondedAt(Instant.now());
        returnRequestRepository.save(rr);
        log.info("Return auto-escalated by monitor: returnId={}", returnId);
        Transaction tx = rr.getTransaction();
        // Use the buyer as the raisedBy for monitor-triggered escalation
        // — they're the party harmed by seller non-response.
        disputeService.createDisputeForEscalatedReturn(
                tx.getId(), tx.getBuyer(),
                "Return ID: " + returnId + " auto-escalated by deadlock monitor — "
                        + "seller didn't respond within "
                        + EscrowConstants.SELLER_DEADLINE_HOURS + " hours.");
        notifyEscalation(tx,
                "the seller didn't respond within "
                        + EscrowConstants.SELLER_DEADLINE_HOURS + " hours");
    }


    // ── Scheduled stale-mandated-return monitor (Section 4.2 Stage 1b) ──

    /**
     * Watches dispute-mandated returns for stalls. Unlike the deadlock monitor
     * above, this NEVER auto-escalates — the originating dispute is already
     * resolved, so a stalled mandated return is an admin-attention problem,
     * not a new dispute. Each live state has its own clock: REQUESTED →
     * createdAt (seller owes the return address), ACCEPTED → respondedAt
     * (buyer owes the shipment), IN_TRANSIT → logistics assignedAt (seller
     * owes the receipt confirmation that releases the refund). The sweep
     * touches only basic fields and IDs; per-item work goes through the
     * @Lazy self proxy so findById's entity graph loads the transaction.
     * Section 4.3 extends the same switch with the fee-handshake timestamps.
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 120000)
    public void runMandatedReturnStaleMonitor() {
        Instant now = Instant.now();
        List<ReturnRequest> live = returnRequestRepository
                .findByDisputeIsNotNullAndStatusIn(IN_PROGRESS_RETURN_STATUSES);

        List<Long> staleIds = live.stream()
                .filter(r -> {
                    Instant clock = stateClock(r);
                    return clock != null && now.isAfter(
                            clock.plus(EscrowConstants.SELLER_DEADLINE_HOURS, ChronoUnit.HOURS));
                })
                .map(ReturnRequest::getId)
                .toList();

        log.info("Mandated-return stale monitor: {} live mandated return(s), {} stale",
                live.size(), staleIds.size());

        for (Long returnId : staleIds) {
            try {
                self.flagStaleMandatedReturn(returnId, now);
            } catch (Exception e) {
                log.error("Failed to flag stale mandated return {}: {}",
                        returnId, e.getMessage(), e);
            }
        }
    }

    /**
     * Public so it can be invoked via the @Lazy self proxy — each flag gets
     * its own transaction, and findById's entity graph eagerly loads the
     * transaction for the notification copy. WARN fires on every run while
     * stale; the admin notification fires only inside the crossing window
     * (staleness under 2× the monitor interval — the widened window means a
     * restart straddling one cycle can't swallow it, at the cost of typically
     * two pings per stalled state). Never auto-escalates, never mutates state.
     */
    @Transactional(rollbackFor = Exception.class)
    public void flagStaleMandatedReturn(Long returnId, Instant now) {
        ReturnRequest rr = returnRequestRepository.findById(returnId)
                .orElseThrow(() -> new EntityValidationException(
                        "Return not found: " + returnId));
        Instant clock = stateClock(rr);
        if (clock == null) {
            return;
        }
        Instant threshold = clock.plus(EscrowConstants.SELLER_DEADLINE_HOURS, ChronoUnit.HOURS);
        if (now.isBefore(threshold)) {
            return;  // raced a state change since the sweep — no longer stale
        }
        String waitingOn = switch (rr.getStatus()) {
            case REQUESTED  -> "the seller's return address";
            case ACCEPTED   -> "the buyer to ship the item back";
            case IN_TRANSIT -> "the seller to confirm receipt";
            default         -> null;  // state moved on since the sweep
        };
        if (waitingOn == null) {
            return;
        }
        Transaction tx = rr.getTransaction();
        log.warn("Stale mandated return: returnId={}, txId={}, state={}, waiting on {}",
                rr.getId(), tx.getId(), rr.getStatus(), waitingOn);

        long staleMs = now.toEpochMilli() - threshold.toEpochMilli();
        if (staleMs < 2L * EscrowConstants.MONITOR_INTERVAL_MS) {
            String body = "Mandated return ID: " + rr.getId() + " on transaction ID: " + tx.getId()
                    + " (\"" + tx.getItemTitle() + "\") has waited more than "
                    + EscrowConstants.SELLER_DEADLINE_HOURS + " hours for " + waitingOn
                    + ". The buyer's refund is blocked until it moves.";
            for (User admin : userRepository.findByRole(UserRole.ADMIN)) {
                notificationService.createInAppAndEmailNotification(
                        admin, "Stalled Mandated Return", body);
            }
        }
    }


    // ── Helpers ─────────────────────────────────────────────────────────

    /**
     * Whether the seller owes a return-shipping-fee contribution for this
     * return, read off the fault attribution carried from the dispute. Drives
     * both the handshake methods (no handshake when nothing is owed) and the
     * markShipped gate (no fee gate when nothing is owed). SELLER_FAULT — full;
     * SHARED — half; BUYER_FAULT or null (voluntary return) — nothing, so the
     * buyer ships directly. PICKUP is handled separately in the gate (no
     * logistics, no fee regardless of fault).
     */
    public boolean sellerOwesReturnFee(ReturnRequest rr) {
        // Responsibility transfer: once the buyer has explicitly accepted
        // covering the fee, no seller fee is owed — every consumer of this
        // check (fee block, markShipped gate, evidence channel, contested-fee
        // terminal) dissolves through this one switch. faultType is untouched:
        // it remains the dispute's fault audit, not the fee switch.
        if (rr.getBuyerFeeCoverAcceptedAt() != null) {
            return false;
        }
        FaultType fault = rr.getFaultType();
        return fault == FaultType.SELLER_FAULT || fault == FaultType.SHARED;
    }

    /**
     * Fee never-sent terminal — whose court is the pre-send fee pipeline in?
     * SELLER-court iff no cover request is awaiting the buyer's answer AND a
     * figure is in front of the seller: a pending proposal (accept/decline
     * owed) or a locked-unsent agreedFee (the transfer owed). Everything else
     * is buyer-court (propose, re-propose after a decline, or answer a cover
     * request). Derived fresh from live fields at every use — the TRUTH the
     * forfeiture gate requires alongside the clock (defense-in-depth: a missed
     * touch-point can only under-run the clock, never forfeit early).
     */
    private boolean isFeeStallSellerCourt(ReturnRequest rr) {
        boolean coverPending = rr.getBuyerFeeCoverRequestedAt() != null
                && rr.getBuyerFeeCoverAcceptedAt() == null
                && rr.getBuyerFeeCoverDeclinedAt() == null;
        if (coverPending) {
            return false;
        }
        return rr.getAgreedFee() != null || rr.getProposedFee() != null;
    }

    /**
     * Pause the fee-stall cure clock (seller-court exit). No-op unless the
     * clock is RUNNING (deadline set) — so a transfer from buyer-court (e.g. a
     * cover request made while no proposal was live) touches nothing. Clamped
     * at zero: elapsed time is never refunded by a late transfer.
     */
    private void pauseFeeStallClock(ReturnRequest rr) {
        if (rr.getFeeStallCureDeadline() == null) {
            return;
        }
        long remaining = Math.max(0, java.time.Duration.between(
                Instant.now(), rr.getFeeStallCureDeadline()).getSeconds());
        rr.setFeeStallCureRemainingSeconds(remaining);
        rr.setFeeStallCureDeadline(null);
    }

    /**
     * Resume the fee-stall cure clock — iff it is PAUSED (remainder held) AND
     * the state AFTER the calling transition derives as seller-court. Call
     * AFTER the transition's fields are set. A decline that lands in deep
     * buyer-court (no proposal, no lock) leaves the clock paused; the buyer's
     * re-proposal is what resumes it. Accrual, not reset: the remainder
     * carries, so decline-cycling cannot refund consumed stall time.
     */
    private void resumeFeeStallClockIfSellerCourt(ReturnRequest rr) {
        if (rr.getFeeStallCureRemainingSeconds() == null) {
            return;
        }
        if (!isFeeStallSellerCourt(rr)) {
            return;
        }
        rr.setFeeStallCureDeadline(
                Instant.now().plusSeconds(rr.getFeeStallCureRemainingSeconds()));
        rr.setFeeStallCureRemainingSeconds(null);
    }

    private ReturnRequest loadReturn(Long returnId) {
        return returnRequestRepository.findById(returnId)
                .orElseThrow(() -> new EntityValidationException(
                        "Return not found: " + returnId));
    }

    /** Admin-role guard for the admin-only return levers (#16). */
    private void requireAdminRole(User user, String action) {
        if (user.getRole() == null || user.getRole() != UserRole.ADMIN) {
            throw new AccessDeniedException("Only an admin can " + action);
        }
    }

    // 8-char alphabet, ambiguous characters (0/O/1/I) removed so the code is
    // unambiguous when read off a screen and typed by the seller. Mirrors the
    // forward generator's design — random + globally-uniqueness-checked + case-
    // insensitive (stored uppercase) — without the DeliveryConfirmation coupling.
    private static final char[] CODE_ALPHABET =
            "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final SecureRandom CODE_RANDOM = new SecureRandom();

    private String generateReturnCollectionCode() {
        // do-while on global uniqueness, mirroring the forward existsBy loop.
        String code;
        do {
            StringBuilder sb = new StringBuilder(8);
            for (int i = 0; i < 8; i++) {
                sb.append(CODE_ALPHABET[CODE_RANDOM.nextInt(CODE_ALPHABET.length)]);
            }
            code = sb.toString();
        } while (returnRequestRepository.existsByReturnCollectionCode(code));
        return code;
    }

    private void notifyEscalation(Transaction tx, String detail) {
        String body = "The return for \"" + tx.getItemTitle()
                + "\" has been escalated to a dispute — " + detail
                + ". An admin will review and decide.";
        notificationService.createInAppAndEmailNotification(tx.getBuyer(), "Return Escalated", body);
        notificationService.createInAppAndEmailNotification(tx.getSeller(), "Return Escalated", body);
    }

    /**
     * The per-state clock for a mandated return: when the current state began,
     * which is what staleness is measured from. Touches only basic fields and
     * the logistics repo (own implicit transaction) — safe to call from the
     * un-transactional monitor sweep.
     */
    private Instant stateClock(ReturnRequest rr) {
        return switch (rr.getStatus()) {
            case REQUESTED  -> rr.getCreatedAt();
            case ACCEPTED   -> rr.getRespondedAt() != null ? rr.getRespondedAt() : rr.getCreatedAt();
            case IN_TRANSIT -> returnLogisticsRepository.findByReturnRequestId(rr.getId())
                    .map(ReturnLogistics::getAssignedAt)
                    .orElse(rr.getRespondedAt() != null ? rr.getRespondedAt() : rr.getCreatedAt());
            default         -> null;
        };
    }


    /**
     * Read-only fetch with party-or-admin authorization.
     */
    @Transactional(readOnly = true)
    public ReturnRequest fetchForViewer(Long returnId, User viewer) {
        ReturnRequest rr = loadReturn(returnId);
        Transaction tx = rr.getTransaction();
        boolean isParty = tx.getBuyer().getId().equals(viewer.getId())
                || tx.getSeller().getId().equals(viewer.getId());
        boolean isAdmin = viewer.getRole() != null
                && viewer.getRole().name().equals("ADMIN");
        if (!isParty && !isAdmin) {
            throw new AccessDeniedException(
                    "You don't have access to this return request");
        }
        return rr;
    }

    /**
     * The latest return on a transaction (any status), with its dispute-origin
     * flag and logistics, for the inline return card on the transaction-detail
     * pages. Read-only; computed inside the transaction so the controller can
     * read the flag and the logistics under open-in-view=false without lazy
     * surprises. Empty when the transaction has never had a return.
     */
    /**
     * Transaction ids (where the user is a party) with an in-progress return
     * (REQUESTED/ACCEPTED/IN_TRANSIT) — for the dashboard "Awaiting return"
     * overlay (obs 2/3). Uses IN_PROGRESS_RETURN_STATUSES, the same set the
     * detail page checks against, so a COMPLETED/REJECTED return yields no
     * overlay on either surface.
     */
    @Transactional(readOnly = true)
    public java.util.Set<Long> transactionIdsAwaitingReturn(User user) {
        return returnRequestRepository.findTransactionIdsWithReturnInStatus(
                user, IN_PROGRESS_RETURN_STATUSES);
    }

    @Transactional(readOnly = true)
    public Optional<ReturnSummary> latestReturnForTransaction(Transaction tx) {
        return returnRequestRepository.findByTransaction(tx).stream()
                .max(Comparator.comparing(ReturnRequest::getCreatedAt))
                .map(rr -> new ReturnSummary(
                        rr,
                        rr.getDispute() != null,
                        sellerOwesReturnFee(rr),
                        returnLogisticsRepository.findByReturnRequestId(rr.getId()).orElse(null)));
    }

    /**
     * Flat view backing the return card: the return itself, whether it was
     * mandated by a resolved dispute, whether the seller owes a return-fee
     * contribution (drives the fee-handshake UI — single source of truth via
     * sellerOwesReturnFee), and its logistics (null until accepted).
     */
    public record ReturnSummary(ReturnRequest request, boolean fromDispute,
                                boolean feeOwed, ReturnLogistics logistics) {}
}