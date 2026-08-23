package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.DisputeMessage;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.*;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.repository.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alarina.config.EscrowConstants;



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

    /**
     * The statuses where a dispute is still "live" — not yet resolved or closed.
     * DEFERRED (on hold) counts as live: no second dispute can be raised, the
     * counterparty can still respond, and a buyer confirming receipt still
     * closes it. Resolution itself stays gated on UNDER_REVIEW (see resolve),
     * so an admin must resume a held case before deciding it.
     */
    private static final Set<DisputeStatus> ACTIVE_DISPUTE_STATUSES = Set.of(
            DisputeStatus.OPEN,
            DisputeStatus.UNDER_REVIEW,
            DisputeStatus.DEFERRED);

    /** Timezone for interpreting the LocalDate delivery deadline when computing
     *  a default hold-until (instants are stored in UTC, displayed in WAT). */
    private static final ZoneId WAT = ZoneId.of("Africa/Lagos");

    /** Formats a hold-until instant for WAT display in the on-hold notifications. */
    private static final java.time.format.DateTimeFormatter HOLD_FMT =
            java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm").withZone(WAT);

    private final DisputeRepository disputeRepository;
    private final DisputeMessageRepository disputeMessageRepository;
    private final TransactionRepository transactionRepository;
    private final EscrowRecordRepository escrowRecordRepository;
    private final NotificationService notificationService;
    private final CancellationRequestRepository cancellationRequestRepository;
    private final ReturnRequestRepository returnRequestRepository;
    private final UserRepository userRepository;
    private final RefundService refundService;
    private final TransactionFeeService transactionFeeService;
    private final DisputeService self;

    /** Hours after the delivery deadline that a held dispute defaults to, when
     *  an admin defers without choosing a date. Overridable via configuration. */
    @Value("${alarina.dispute.deferral-buffer-hours:48}")
    private long deferralBufferHours;

    /** Hours the counterparty has to respond to a dispute before an admin may
     *  resolve it on their silence (obs 19). The resolution gate clears when the
     *  counterparty responds or this window elapses, whichever first. Pushed
     *  forward on resume so a delivery-hold can't consume it. */
    @Value("${alarina.dispute.response-window-hours:48}")
    private long responseWindowHours;

    public DisputeService(DisputeRepository disputeRepository,
                          DisputeMessageRepository disputeMessageRepository,
                          TransactionRepository transactionRepository,
                          EscrowRecordRepository escrowRecordRepository,
                          NotificationService notificationService,
                          CancellationRequestRepository cancellationRequestRepository,
                          ReturnRequestRepository returnRequestRepository,
                          UserRepository userRepository,
                          RefundService refundService,
                          TransactionFeeService transactionFeeService,
                          @Lazy DisputeService self) {
        this.disputeRepository = disputeRepository;
        this.disputeMessageRepository = disputeMessageRepository;
        this.transactionRepository = transactionRepository;
        this.escrowRecordRepository = escrowRecordRepository;
        this.notificationService = notificationService;
        this.cancellationRequestRepository = cancellationRequestRepository;
        this.returnRequestRepository = returnRequestRepository;
        this.userRepository = userRepository;
        this.refundService = refundService;
        this.transactionFeeService = transactionFeeService;
        this.self = self;
    }

    // ── Manual dispute creation (buyer or seller) ───────────────────────

    @Transactional(rollbackFor = Exception.class)
    public Dispute createDispute(Long txId, User raisedBy, String reason,
                                 DisputeReasonType reasonType) {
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
        // A seller may not raise their OWN dispute during the delivery grace. While
        // the item may still be arriving, the seller's role is to respond to any
        // buyer dispute, not to counter-raise — the admin needs both sides, and a
        // seller-raised "buyer won't confirm" dispute only makes sense once the
        // grace has lapsed. That moment is marked by graceExpiryWarnedAt, which the
        // monitor stamps when it warns (so this gate opens within one monitor
        // interval of the grace ending — an accepted lag). Scoped to the warned
        // modes: PICKUP has no delivery grace (it completes at collection), so a
        // PICKUP seller is not gated. The buyer is never gated here — they may
        // dispute a genuine delivery problem during the grace.
        boolean isSeller = tx.getSeller().getId().equals(raisedBy.getId());
        boolean warnedMode = tx.getDeliveryMode() == DeliveryMode.STANDARD_COURIER
                || tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH;
        if (isSeller && warnedMode
                && tx.getStatus() == TransactionStatus.DISPATCHED
                && tx.getGraceExpiryWarnedAt() == null) {
            throw new InvalidStateException(
                    "You can't raise a dispute yet — the delivery grace period is still "
                            + "running. If the buyer has raised a dispute you can respond to it; "
                            + "otherwise your option to raise one opens once the delivery grace "
                            + "has passed.");
        }
        // Block if there's already an open or under-review dispute on this tx
        boolean hasActive = disputeRepository.findByTransaction(tx).stream()
                .anyMatch(d -> ACTIVE_DISPUTE_STATUSES.contains(d.getStatus()));
        if (hasActive) {
            throw new InvalidStateException(
                    "Transaction already has an active dispute");
        }
        // Block a fresh dispute while a mandated return (from a prior FAVOUR_BUYER
        // "refund after return" resolution) is still in flight — otherwise a buyer
        // who dislikes the verdict could re-open a matter that was already decided.
        boolean hasOpenMandatedReturn = returnRequestRepository.findByTransaction(tx).stream()
                .anyMatch(r -> r.getDispute() != null
                        && (r.getStatus() == ReturnStatus.REQUESTED
                        || r.getStatus() == ReturnStatus.ACCEPTED
                        || r.getStatus() == ReturnStatus.IN_TRANSIT));
        if (hasOpenMandatedReturn) {
            throw new InvalidStateException(
                    "This transaction has a return in progress from a resolved dispute. "
                            + "It can't be disputed again until that return is completed.");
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
        // obs 9: the structured category (buyer disputes only; null for seller-
        // raised, which downstream reads as "no delivered-signal").
        d.setReasonType(reasonType);
        // obs 19: start the counterparty's response window now. The admin can't
        // resolve on silence until it elapses (or the counterparty responds).
        d.setResponseDeadline(Instant.now().plus(responseWindowHours, ChronoUnit.HOURS));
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
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "). Reason: "
                        + reason + ". An admin will review.");

        notifyAdminsOfDispute(tx, "Raised by " + raisedBy.getFullName() + ".");

        return saved;
    }

    /**
     * The buyer's inspection-window return request. During the inspection window
     * (the deal is DELIVERED, within deliveredAt + INSPECTION_WINDOW_HOURS) the
     * buyer sees a "Request a Return/Refund" button; behind the scenes it raises
     * a dispute, so it reuses the whole tested dispute -> resolve -> mandated-
     * return chain. This wrapper adds only the guards createDispute doesn't: it is
     * buyer-only, the deal must be in the inspection window (DELIVERED and still
     * within the window), and NOT_DELIVERED is rejected because the buyer has
     * confirmed receipt (the item was delivered). Everything else — the active-
     * dispute block, the in-flight mandated-return block, the pending-cancellation
     * block, and the notifications — is enforced by createDispute, which this
     * delegates to. Its own @Transactional is the boundary; the internal call to
     * createDispute joins it.
     */
    @Transactional(rollbackFor = Exception.class)
    public Dispute raiseInspectionReturn(Long txId, User buyer, String reason,
                                         DisputeReasonType reasonType) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        // Buyer-only — the inspection return is the buyer's action.
        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException(
                    "Only the buyer can request a return during the inspection window");
        }
        // Must be in the inspection window: DELIVERED (inspecting) ...
        if (tx.getStatus() != TransactionStatus.DELIVERED) {
            throw new InvalidStateException(
                    "A return can only be requested during the inspection window, "
                            + "after you confirm receipt of the item.");
        }
        // ... and still within it (deliveredAt + the inspection window).
        if (tx.getDeliveredAt() == null
                || Instant.now().isAfter(tx.getDeliveredAt()
                .plus(EscrowConstants.INSPECTION_WINDOW_HOURS, ChronoUnit.HOURS))) {
            throw new InvalidStateException(
                    "The inspection window has ended for this transaction, "
                            + "so a return can no longer be requested.");
        }
        // The item WAS delivered (the buyer confirmed receipt), so "not delivered"
        // is not a valid category here — the form omits it, and the server refuses
        // it (the form is a convenience, never the guard).
        if (reasonType == DisputeReasonType.NOT_DELIVERED) {
            throw new InvalidStateException(
                    "A return can't be requested as 'not delivered' — you confirmed "
                            + "receipt of this item. Choose the category that describes the "
                            + "problem with it.");
        }

        // Delegate to createDispute for every other guard and the notifications.
        return createDispute(txId, buyer, reason, reasonType);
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
        d.setResponseDeadline(Instant.now().plus(responseWindowHours, ChronoUnit.HOURS));
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute auto-created from escalated return: disputeId={}, txId={}",
                saved.getId(), txId);

        notifyAdminsOfDispute(tx, "Auto-escalated from a return.");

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
                        tx, ACTIVE_DISPUTE_STATUSES)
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
        // obs 19: the counterparty responding clears the resolution gate. This
        // path is already counterparty-only (the raiser is rejected above), so
        // the responder here is by definition the counterparty.
        if (d.getCounterpartyRespondedAt() == null) {
            d.setCounterpartyRespondedAt(Instant.now());
        }
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute response recorded: disputeId={}, txId={}, responderId={}",
                saved.getId(), tx.getId(), responder.getId());

        notificationService.createInAppAndEmailNotification(
                d.getRaisedBy(),
                "Dispute Response Added",
                "The other party has responded to your dispute on \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + "). An admin will review both sides.");

        return saved;
    }

    // ── Dispute conversation thread (obs 14) ────────────────────────────

    /**
     * Either party adds a message to the active dispute's thread. Unlike
     * respondToDispute (which overwrites a single field), messages accumulate —
     * so the raiser can follow up (e.g. "the item arrived damaged") and the
     * admin sees the whole history. Allowed for both parties while the dispute
     * is active (OPEN/UNDER_REVIEW/DEFERRED); not gated by the delivery window.
     */
    @Transactional(rollbackFor = Exception.class)
    public DisputeMessage addMessage(Long txId, User sender, String body) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        Dispute d = disputeRepository
                .findFirstByTransactionAndStatusInOrderByCreatedAtDesc(
                        tx, ACTIVE_DISPUTE_STATUSES)
                .orElseThrow(() -> new InvalidStateException(
                        "There is no active dispute on this transaction to add a message to."));

        boolean isParty = tx.getBuyer().getId().equals(sender.getId())
                || tx.getSeller().getId().equals(sender.getId());
        if (!isParty) {
            throw new AccessDeniedException("Only the buyer or seller can post to a dispute");
        }

        DisputeMessage m = new DisputeMessage();
        m.setDispute(d);
        m.setSender(sender);
        m.setBody(body.trim());
        DisputeMessage saved = disputeMessageRepository.save(m);

        // obs 19: a message from the COUNTERPARTY (non-raiser) clears the
        // resolution gate — they've had their say. A message from the raiser does
        // NOT (they already had their say by raising it); without this guard, a
        // raiser posting to the thread would clear their own gate before the
        // counterparty ever responded.
        //
        // #16b: round two inverts the gated party. The two branches below have
        // OPPOSITE sender-vs-raiser conditions for two different fields, and they
        // compose without interfering — verified across all four (round × sender)
        // cases:
        //   1. round-1 non-raiser post (reJudgmentOpenedAt==null): round-1 fires;
        //      round-2 guarded off by reJudgmentOpenedAt==null.
        //   2. round-1 raiser post: round-1 inert (sender==raiser); round-2 off.
        //   3. round-2 raiser(buyer) post (reJudgmentOpenedAt!=null): round-1
        //      inert (sender==raiser) → frozen counterpartyRespondedAt untouched;
        //      round-2 fires.
        //   4. round-2 non-raiser(seller) post: round-1 inert because
        //      counterpartyRespondedAt is already non-null (frozen from round 1) —
        //      the `&& == null` check protects it; round-2 off (sender!=raiser).
        // The case-4 protection IS round-1's own `&& counterpartyRespondedAt ==
        // null`. Do NOT remove it.
        boolean senderIsRaiser = sender.getId().equals(d.getRaisedBy().getId());
        if (!senderIsRaiser && d.getCounterpartyRespondedAt() == null) {
            d.setCounterpartyRespondedAt(Instant.now());
            disputeRepository.save(d);
        }
        // #16b round two: the BUYER (the raiser) responding to the seller's
        // wrong-item claim clears the re-judgment gate. Three-part guard mirrors
        // round-one's structure: sender is the raiser + in re-judgment + not
        // already stamped. On clearing, notify the resolving admin — in B-light
        // there is no timer surfacing the hold lifting, so this is the only
        // signal that re-resolution is now unblocked.
        if (senderIsRaiser && d.getReJudgmentOpenedAt() != null
                && d.getReJudgmentRespondedAt() == null) {
            d.setReJudgmentRespondedAt(Instant.now());
            disputeRepository.save(d);
            if (d.getResolvedBy() != null) {
                notificationService.createInAppNotification(
                        d.getResolvedBy(),
                        "Buyer Responded — Re-judgment Ready",
                        "The buyer has responded to the wrong-item claim on dispute ID: " + d.getId()
                                + " (" + tx.getItemTitle() + "). You can now re-resolve it.");
            }
        }

        log.info("Dispute message added: messageId={}, disputeId={}, txId={}, senderId={}",
                saved.getId(), d.getId(), tx.getId(), sender.getId());

        // Notify the other party (the one who didn't post).
        User other = tx.getBuyer().getId().equals(sender.getId())
                ? tx.getSeller() : tx.getBuyer();
        notificationService.createInAppAndEmailNotification(
                other,
                "New Dispute Message",
                "A new message was added to the dispute on \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + "). An admin will review the full thread.");

        return saved;
    }

    /**
     * The counterparty explicitly acknowledges they have no further response,
     * clearing the resolution gate so an admin can resolve without waiting out
     * the response window (obs 19). This is a procedural waiver, NOT a
     * concession: the admin still decides the outcome — the counterparty is
     * just saying "I've been heard, proceed." It exists alongside the message
     * thread for the counterparty who has nothing to add but wants to unblock,
     * for whom the only alternative would be posting a hollow message.
     *
     * <p>Guarded to the counterparty (non-raiser) on an active dispute. The
     * already-responded case is handled idempotently — returns the dispute
     * unchanged rather than throwing — because the acknowledge button can still
     * be on screen after the counterparty posts a message that clears the gate;
     * clicking it then is a harmless no-op, not an error.
     */
    @Transactional(rollbackFor = Exception.class)
    public Dispute acknowledgeDispute(Long txId, User actor) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        Dispute d = disputeRepository
                .findFirstByTransactionAndStatusInOrderByCreatedAtDesc(
                        tx, ACTIVE_DISPUTE_STATUSES)
                .orElseThrow(() -> new InvalidStateException(
                        "There is no active dispute on this transaction to acknowledge."));

        boolean isParty = tx.getBuyer().getId().equals(actor.getId())
                || tx.getSeller().getId().equals(actor.getId());
        if (!isParty) {
            throw new AccessDeniedException("Only the buyer or seller can acknowledge a dispute");
        }
        if (d.getRaisedBy().getId().equals(actor.getId())) {
            throw new InvalidStateException(
                    "You raised this dispute — only the other party can acknowledge it.");
        }

        // Idempotent: if they've already responded (by message, response, or a
        // prior acknowledge), this is a no-op. Lets the endpoint flash a benign
        // "already responded" rather than surfacing an error on a stale-UI click.
        if (d.getCounterpartyRespondedAt() != null) {
            return d;
        }

        d.setCounterpartyRespondedAt(Instant.now());
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute acknowledged by counterparty: disputeId={}, txId={}, actorId={}",
                saved.getId(), tx.getId(), actor.getId());

        // Tell the raiser the gate is clear and the admin can now resolve.
        notificationService.createInAppAndEmailNotification(
                d.getRaisedBy(),
                "Dispute Acknowledged",
                "The other party has acknowledged your dispute on \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") with no further response. An admin can now "
                        + "resolve it.");

        // And tell the admins the response gate has cleared — second caller of
        // the dispute-notify primitive (obs 19), distinct from raise-time.
        notifyAdminsOfDispute(tx, "The other party acknowledged — ready to resolve.");

        return saved;
    }

    /** Every message on a dispute, oldest first, for the conversation thread. */
    @Transactional(readOnly = true)
    public List<DisputeMessage> messagesForDispute(Dispute dispute) {
        return disputeMessageRepository.findByDisputeOrderByCreatedAtAsc(dispute);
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
                           BigDecimal partialRefundAmount, FaultType faultType,
                           boolean requireReturn) {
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

        // FAVOUR_SELLER_BAD_RETURN is a re-judgment-only outcome: it rejects the
        // buyer's mandated return as bad-faith and keeps escrow with the seller.
        // It makes no sense on a first-round dispute (no return to reject yet),
        // so it's valid ONLY when re-judgment is open. The buyer note is
        // mandatory — a thin-evidence judgment that costs the buyer both the
        // refund and the returned item must be recorded for them.
        if (outcome == DisputeOutcome.FAVOUR_SELLER_BAD_RETURN) {
            if (d.getReJudgmentOpenedAt() == null) {
                throw new InvalidStateException(
                        "The bad-return outcome is only available when re-judging a seller's "
                                + "wrong-item report. Re-open the dispute for re-judgment first.");
            }
            if (buyerNote == null || buyerNote.isBlank()) {
                throw new EntityValidationException(
                        "A note to the buyer is required for a bad-return outcome — record why "
                                + "the returned item is judged wrong/not-as-described, since the "
                                + "buyer forfeits both the refund and the returned item.");
            }
        }

        // obs 19: the counterparty must have had their say, or the response
        // window must have elapsed, before an admin can resolve. This is a
        // non-discretionary gate — it doesn't ask the admin to judge whether the
        // evidence is "clear enough" to skip the wait, which is exactly the
        // railroading risk the window exists to prevent. Silence past the window
        // is itself informative and lets resolution proceed. Legacy disputes with
        // a null responseDeadline are treated as having no window (immediately
        // resolvable — the pre-obs-19 behaviour, so old in-flight cases aren't
        // stranded).
        // obs 19 / #16b: hold resolution until the party who must be heard has
        // responded. The gated party INVERTS between rounds:
        //   • Round one (reJudgmentOpenedAt == null): the counterparty (non-
        //     raiser) must be heard, or the window must elapse. Original gate.
        //   • Round two (reJudgmentOpenedAt != null): the BUYER (raiser) must
        //     respond to the seller's wrong-item claim. No deadline clause —
        //     B-light holds for an actual response, not release-on-silence.
        if (d.getReJudgmentOpenedAt() != null) {
            if (d.getReJudgmentRespondedAt() == null) {
                throw new InvalidStateException(
                        "This re-judged dispute can't be re-resolved yet — the buyer hasn't "
                                + "responded to the wrong-item claim. It unlocks once they respond.");
            }
        } else if (d.getCounterpartyRespondedAt() == null
                && d.getResponseDeadline() != null
                && Instant.now().isBefore(d.getResponseDeadline())) {
            throw new InvalidStateException(
                    "The other party still has until "
                            + HOLD_FMT.format(d.getResponseDeadline())
                            + " (WAT) to respond to this dispute. You can resolve it once they "
                            + "respond or acknowledge, or after that time passes.");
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

        // A mandated return needs a fault attribution to drive the return-fee
        // handshake (Section 4.3): the fault decides whether the seller owes a
        // shipping-fee contribution (SELLER_FAULT/SHARED) or not (BUYER_FAULT).
        // Without it, a refund-after-return resolution would create a return with
        // null fault and the handshake would silently never fire. So when the
        // admin chooses FAVOUR_BUYER + refund-after-return, fault is mandatory.
        // (Refund-now and non-FAVOUR_BUYER outcomes don't open a return, so fault
        // stays optional there — null means a plain full refund.)
        if (outcome == DisputeOutcome.FAVOUR_BUYER && requireReturn && faultType == null) {
            throw new EntityValidationException(
                    "Select who was at fault — a mandated return needs a fault attribution to "
                            + "determine the return-shipping fee. Choose Seller, Buyer, or Shared.");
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

                // The buyer's refund is always the full amount escrow held. The
                // fault-based reduction that used to live here retired with the
                // fee restructure: the seller's 1% platform fee is now collected
                // as its own charge at dispatch, not netted out of the buyer's
                // refund, so shrinking the refund by the seller's fee would
                // double-collect it. The buyer's own 1% was never escrowed (it's
                // retained automatically), so there is nothing to deduct on that
                // side either. Every post-dispute refund site now pays what
                // escrow held — refund-now and refund-after-return alike. faultType
                // still drives the return-shipping fee handshake (Section 4.3); it
                // no longer affects the refund amount. Legacy deals with no seller
                // fee charge pay the full held amount too (the platform forgoes the
                // seller's 1% on that draining cohort rather than keep the fault
                // switch alive to claw a seller's fee out of a buyer's refund).
                BigDecimal heldAmount = escrow.getHeldAmount();
                computedRefundAmount = heldAmount;
                log.info("FAVOUR_BUYER refund = full held amount: faultType={}, heldAmount={}",
                        faultType, heldAmount);

                if (requireReturn) {
                    // Refund-after-return: nothing moves yet. The buyer must ship the
                    // item back and the seller confirm receipt before any money changes
                    // hands — this closes the obs-6 hole (buyer keeping item + refund).
                    // Escrow stays HELD and the transaction keeps its current state; a
                    // mandated ReturnRequest is opened, linked to this dispute.
                    // ReturnService.confirmReceived() performs the final escrow →
                    // REFUNDED and tx → REFUNDED flip. Only valid once the buyer
                    // actually has the item (DISPATCHED/DELIVERED).
                    if (tx.getStatus() != TransactionStatus.DISPATCHED
                            && tx.getStatus() != TransactionStatus.DELIVERED) {
                        throw new InvalidStateException(
                                "Refund-after-return is only possible once the item has been "
                                        + "dispatched to the buyer. For an item that never shipped, "
                                        + "use refund-now instead.");
                    }
                    // #16b double-return guard: a second FAVOUR_BUYER+return
                    // resolution (reachable now that re-judgment can re-resolve a
                    // dispute) must NOT spawn a second mandated return. One mandated
                    // return per transaction — any prior mandated return (live OR
                    // terminal) blocks a new one. The createDispute path has its own
                    // in-flight guard, but it doesn't cover re-resolution through
                    // resolve(), so this guard is independently required here.
                    boolean mandatedExists = returnRequestRepository
                            .findByTransaction(tx).stream()
                            .anyMatch(r -> r.getDispute() != null);
                    if (mandatedExists) {
                        throw new InvalidStateException(
                                "A mandated return already exists for this transaction — resolve "
                                        + "to a different outcome (the existing return governs the "
                                        + "item's fate).");
                    }
                    ReturnRequest mandated = new ReturnRequest();
                    mandated.setTransaction(tx);
                    mandated.setDispute(d);
                    // Carry the admin's fault attribution onto the return so the
                    // markShipped fee-handshake gate (Section 4.3) is self-contained —
                    // it reads faultType off the return row rather than re-deriving from
                    // the dispute. May be null if the admin resolved without setting a
                    // fault; the handshake treats null as "no seller fee owed".
                    mandated.setFaultType(faultType);
                    mandated.setReason("Return mandated by dispute ID: " + d.getId()
                            + ", resolved in the buyer's favour.");
                    mandated.setStatus(ReturnStatus.REQUESTED);
                    ReturnRequest savedReturn = returnRequestRepository.save(mandated);
                    log.info("FAVOUR_BUYER refund-after-return — escrow stays HELD, mandated "
                                    + "return created: returnId={}, txId={}, pendingRefund={}",
                            savedReturn.getId(), tx.getId(), computedRefundAmount);
                    // Escrow untouched (stays HELD); tx status unchanged. The refund
                    // amount is recorded as pending in the resolution notes below.
                } else {
                    // Refund-now: flip escrow immediately and reverse the deal.
                    escrow.setStatus(EscrowStatus.REFUNDED);
                    escrow.setRefundedAt(now);
                    escrowRecordRepository.save(escrow);
                    log.info("Dispute outcome FAVOUR_BUYER — escrow flipped to REFUNDED: txId={}",
                            tx.getId());
                    tx.setStatus(TransactionStatus.REFUNDED);
                    transactionRepository.save(tx);
                    // A second recordRefundFor on this tx would violate the unique
                    // origin-charge key and roll this resolution back loudly — that
                    // is deliberate (one automated refund per transaction).
                    refundService.recordRefundFor(tx, computedRefundAmount,
                            "Dispute " + d.getId() + " resolved in the buyer's favour "
                                    + "(refund now).");
                }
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
            case FAVOUR_SELLER_BAD_RETURN -> {
                // Re-judgment sided with the seller: the buyer's mandated return
                // is bad-faith (wrong item / worse condition). At this point the
                // original FAVOUR_BUYER+requireReturn left escrow HELD and tx
                // DISPATCHED/DELIVERED, with a mandated return IN_TRANSIT. We now:
                //   • flip escrow HELD→RELEASED (the seller keeps the proceeds),
                //   • complete the transaction,
                //   • VOID the mandated return (the buyer's return is rejected).
                // The buyer forfeits BOTH the refund and the returned item. This
                // is the re-judgment analogue of the void lever's "escrow stays
                // with seller," but here escrow must actively flip (it was HELD,
                // not already RELEASED), so it can't reuse the void lever.
                EscrowRecord escrow = escrowRecordRepository
                        .findByTransactionId(tx.getId())
                        .orElseThrow(() -> new IllegalStateException(
                                "No escrow record for transaction " + tx.getId()));
                escrow.setStatus(EscrowStatus.RELEASED);
                escrow.setReleasedAt(now);
                escrowRecordRepository.save(escrow);

                tx.setStatus(TransactionStatus.COMPLETED);
                tx.setCompletedAt(now);
                transactionRepository.save(tx);

                // Void the mandated return that this re-judgment rejects. Find it
                // the same way reopenForReJudgment did — the mandated return with
                // the wrong-item report. Mark it VOIDED (terminal); completedAt
                // stamps when it was settled. Escrow already handled above.
                ReturnRequest badReturn = returnRequestRepository
                        .findByTransaction(tx).stream()
                        .filter(r -> r.getDispute() != null && r.getWrongItemReportedAt() != null)
                        .findFirst()
                        .orElseThrow(() -> new InvalidStateException(
                                "No wrong-item-reported mandated return found to void for this "
                                        + "bad-return outcome."));
                badReturn.setStatus(ReturnStatus.VOIDED);
                badReturn.setCompletedAt(now);
                returnRequestRepository.save(badReturn);

                log.info("Dispute outcome FAVOUR_SELLER_BAD_RETURN — escrow RELEASED, tx "
                                + "COMPLETED, mandated return {} VOIDED: txId={}",
                        badReturn.getId(), tx.getId());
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
                // A granted cancellation: the deal is called off and the buyer is
                // made WHOLE — refunded their full original funding charge (the
                // agreed amount plus their 1% buyer fee), not just what escrow
                // held. This is the policy line: a cancellation OUTCOME makes the
                // buyer whole, because no deal happened and no service was
                // rendered, so the platform keeps no fee. A merit VERDICT
                // (FAVOUR_BUYER, above) instead pays only escrow.getHeldAmount()
                // — the item value — because that deal DID use the platform's
                // escrow/arbitration service, so the 1% is retained.
                //
                // This makes an admin-granted CANCEL_REFUND pay the SAME amount as
                // an accepted mutual cancellation (CancellationService
                // .acceptCancellation, which pays agreedAmount + buyerFee): the
                // two are the same event (a pre-dispatch cancellation) reached by
                // different routes, so the buyer forced to escalate must not get
                // less than the buyer whose counterparty simply agreed. The
                // amount is anchored to agreedAmount (not heldAmount) because it
                // means "the original charge" — held merely equals agreed today.
                // That charge WAS agreed + buyer fee, so the refund never exceeds
                // what Paystack can reverse, and the expression is textually
                // identical to acceptCancellation's. The transaction is marked
                // CANCELLED (not COMPLETED), so it reads as called-off on both
                // sides. This completes the buyer-fee refund mechanics the old
                // comment deferred to Phase 7.
                EscrowRecord escrow = escrowRecordRepository
                        .findByTransactionId(tx.getId())
                        .orElseThrow(() -> new IllegalStateException(
                                "No escrow record for transaction " + tx.getId()));
                escrow.setStatus(EscrowStatus.REFUNDED);
                escrow.setRefundedAt(now);
                escrowRecordRepository.save(escrow);
                tx.setStatus(TransactionStatus.CANCELLED);
                transactionRepository.save(tx);
                BigDecimal cancellationRefund = tx.getAgreedAmount()
                        .add(transactionFeeService.calculateBuyerFee(tx.getAgreedAmount()));
                refundService.recordRefundFor(tx, cancellationRefund,
                        "Dispute " + d.getId() + " granted a cancellation — full refund "
                                + "(item plus buyer fee) to the buyer.");
                log.info("Dispute outcome CANCEL_REFUND — cancellation granted, escrow "
                                + "REFUNDED, transaction CANCELLED, refund={}, txId={}",
                        cancellationRefund, tx.getId());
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
            if (requireReturn) {
                record.append(" (pending item return)");
            }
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
            if (requireReturn) {
                buyerBody += " Your refund of NGN " + computedRefundAmount
                        + " will be issued once you return the item and the seller confirms"
                        + " receipt.";
            } else {
                buyerBody += " Refund amount: NGN " + computedRefundAmount + ".";
            }
        }
        if (d.getBuyerNote() != null) {
            buyerBody += " Note from the admin: " + d.getBuyerNote();
        }
        String sellerBody = base;
        if (outcome == DisputeOutcome.FAVOUR_BUYER && requireReturn) {
            sellerBody += " The buyer will return the item — provide the return carrier"
                    + " details, then confirm receipt to release the refund.";
        }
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

    // ── Admin: defer (put on hold) and resume ───────────────────────────

    /**
     * Puts an active dispute on hold — used when an item is in transit and
     * should be allowed to arrive before the admin judges. Escrow stays HELD,
     * and the buyer can still confirm receipt during the hold (which closes the
     * case in the seller's favour). Admin-only; the seller cannot lift a hold.
     * If deferredUntil is null it defaults to the delivery deadline plus a
     * configurable buffer (default 48h).
     */
    @Transactional(rollbackFor = Exception.class)
    public Dispute deferDispute(Long disputeId, User admin, Instant deferredUntil) {
        requireAdmin(admin, "defer a dispute");

        Dispute d = loadDispute(disputeId);
        if (d.getStatus() != DisputeStatus.OPEN
                && d.getStatus() != DisputeStatus.UNDER_REVIEW) {
            throw new InvalidStateException(
                    "Only an open or under-review dispute can be put on hold. Current: "
                            + d.getStatus());
        }

        Transaction tx = d.getTransaction();
        Instant until = (deferredUntil != null) ? deferredUntil : defaultDeferralUntil(tx);
        if (until.isBefore(Instant.now())) {
            throw new EntityValidationException("The hold-until time must be in the future.");
        }

        d.setStatus(DisputeStatus.DEFERRED);
        d.setDeferredUntil(until);
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute deferred: disputeId={}, adminId={}, until={}",
                disputeId, admin.getId(), until);

        String body = "The dispute on \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                + ") has been placed on hold by an admin until " + HOLD_FMT.format(until)
                + " (WAT) to give the item time to arrive. If the buyer confirms receipt in "
                + "the meantime, the dispute closes in the seller's favour.";
        notificationService.createInAppAndEmailNotification(tx.getBuyer(),
                "Dispute On Hold", body);
        notificationService.createInAppAndEmailNotification(tx.getSeller(),
                "Dispute On Hold", body);

        return saved;
    }

    /**
     * Lifts a hold, returning the dispute to UNDER_REVIEW so the admin can judge
     * it. Admin-only — the seller cannot resume. Clears deferredUntil so it is
     * set only while a hold is in force.
     */
    @Transactional(rollbackFor = Exception.class)
    public Dispute resumeDispute(Long disputeId, User admin) {
        requireAdmin(admin, "resume a dispute");

        Dispute d = loadDispute(disputeId);
        if (d.getStatus() != DisputeStatus.DEFERRED) {
            throw new InvalidStateException(
                    "Only a deferred dispute can be resumed. Current: " + d.getStatus());
        }

        // obs 19 + obs 13 composition: a delivery-hold must not consume the
        // counterparty's response window. If the window hadn't already elapsed
        // before/by now, give them the full window again from this moment — so a
        // long delivery-deferral can't leave the dispute instantly resolvable on
        // silence the instant the hold lifts (the counterparty had no un-deferred
        // time to respond during the wait). If they already responded, or the
        // window genuinely elapsed before the hold, leave it — resolution is
        // legitimately unblocked.
        if (d.getCounterpartyRespondedAt() == null && d.getResponseDeadline() != null) {
            Instant freshDeadline = Instant.now().plus(responseWindowHours, ChronoUnit.HOURS);
            if (d.getResponseDeadline().isBefore(freshDeadline)) {
                d.setResponseDeadline(freshDeadline);
            }
        }

        d.setStatus(DisputeStatus.UNDER_REVIEW);
        d.setDeferredUntil(null);
        Dispute saved = disputeRepository.save(d);

        log.info("Dispute resumed: disputeId={}, adminId={}, responseDeadline={}",
                disputeId, admin.getId(), d.getResponseDeadline());

        Transaction tx = d.getTransaction();
        String body = "The hold on the dispute for \"" + tx.getItemTitle() + "\" (Transaction ID: "
                + tx.getId() + ") has been lifted; an admin is reviewing it again.";
        notificationService.createInAppNotification(tx.getBuyer(),
                "Dispute Review Resumed", body);
        notificationService.createInAppNotification(tx.getSeller(),
                "Dispute Review Resumed", body);

        return saved;
    }

    // ── Admin: re-open for re-judgment (#16b) ───────────────────────────

    /**
     * Admin re-opens a RESOLVED dispute for re-judgment because the seller
     * reported the mandated-return item was wrong (RESOLVED → UNDER_REVIEW),
     * stamping reJudgmentOpenedAt (the round-two marker). The round-one
     * counterparty fields are left FROZEN as history — not reset — because round
     * two gates on the buyer (reJudgmentRespondedAt) via a separate field, not
     * on the round-one counterparty proxy.
     *
     * <p>The buyer notification here is structurally load-bearing: B-light has no
     * nudge/timer behind it (by design — active admin, engaged buyer), so this
     * single message inherits the ENTIRE buyer-prompt job that round one's
     * window+nudge apparatus performed. It must name the claim and that the
     * buyer's response is what unblocks re-resolution — a generic "your dispute
     * was re-opened" would leave the buyer with nothing to act on and stall the
     * gate with no recovery. Keep it specific.
     */
    @Transactional(rollbackFor = Exception.class)
    public void reopenForReJudgment(Long disputeId, User admin) {
        requireAdmin(admin, "re-open a dispute for re-judgment");
        Dispute d = loadDispute(disputeId);

        if (d.getStatus() != DisputeStatus.RESOLVED) {
            throw new InvalidStateException(
                    "Only a RESOLVED dispute can be re-opened for re-judgment. Current: "
                            + d.getStatus());
        }
        // Re-judgment is once-only: a dispute that was already re-opened for
        // re-judgment (reJudgmentOpenedAt set) and re-resolved cannot be
        // re-opened again. The wrong-item matter gets exactly one re-judgment;
        // a second would re-set reJudgmentOpenedAt and wipe the round-two
        // history. The template hides the button, this enforces it server-side.
        if (d.getReJudgmentOpenedAt() != null) {
            throw new InvalidStateException(
                    "This dispute has already been re-judged once and cannot be re-opened again.");
        }

        // The trigger must exist: a mandated return on this transaction with a
        // seller wrong-item report. Guards against re-opening with no grounds.
        ReturnRequest mandated = returnRequestRepository
                .findByTransaction(d.getTransaction()).stream()
                .filter(r -> r.getDispute() != null && r.getWrongItemReportedAt() != null)
                .findFirst()
                .orElseThrow(() -> new InvalidStateException(
                        "No wrong-item report exists on this dispute's mandated return — "
                                + "nothing to re-judge."));

        // The return must still be live (IN_TRANSIT) to re-judge. If the seller
        // confirmed receipt after reporting (return → COMPLETED, tx → REFUNDED),
        // they accepted the return and the wrong-item matter is moot — there is
        // nothing left to re-judge, and re-opening would re-activate a dispute on
        // an already-settled transaction. Likewise VOIDED/REJECTED are terminal.
        if (mandated.getStatus() != ReturnStatus.IN_TRANSIT) {
            throw new InvalidStateException(
                    "The returned item's status is " + mandated.getStatus() + " — the return is no "
                            + "longer in transit, so there is nothing to re-judge. (If the seller "
                            + "confirmed receipt, they accepted the return and the report is moot.)");
        }

        d.setStatus(DisputeStatus.UNDER_REVIEW);
        d.setReJudgmentOpenedAt(Instant.now());
        // counterpartyRespondedAt / responseDeadline left frozen — history.
        disputeRepository.save(d);

        log.info("Dispute re-opened for re-judgment: disputeId={}, adminId={}, returnId={}",
                disputeId, admin.getId(), mandated.getId());

        Transaction tx = d.getTransaction();
        User buyer = tx.getBuyer();
        notificationService.createInAppAndEmailNotification(
                buyer,
                "Dispute Re-opened — Your Response Needed",
                "The seller reports that the item you returned for \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") was wrong or not as described. The dispute has "
                        + "been re-opened for review — please add your response to the dispute. "
                        + "The admin will re-judge it once you've responded.");
    }

    /**
     * The default hold-until for a transaction: the delivery deadline (WAT start
     * of day) plus the configured buffer. Used when an admin defers without a
     * date, and to pre-fill the admin's date picker in stage 2.
     */
    public Instant defaultDeferralUntil(Transaction tx) {
        // The delivery deadline plus the buffer, but never sooner than the
        // buffer from now — so an already-passed deadline still yields a sane
        // future default the admin can accept as-is.
        Instant deadlineBased = tx.getDeliveryDeadline().atStartOfDay(WAT)
                .plusHours(deferralBufferHours).toInstant();
        Instant nowBased = Instant.now().plusSeconds(deferralBufferHours * 3600);
        return deadlineBased.isAfter(nowBased) ? deadlineBased : nowBased;
    }

    // ── Scheduled response-window nudge monitor (obs 19, sub-stage 3) ───

    /**
     * Sends a ONE-SHOT reminder to the counterparty at the midpoint of their
     * response window, when they haven't responded and the window is still
     * running. Structurally mirrors ReturnService's stale-return monitor
     * (periodic @Scheduled sweep, then per-item work via the @Lazy self proxy
     * so each gets its own transaction), but differs in two deliberate ways:
     *
     * <ol>
     *   <li>Target is the COUNTERPARTY (the non-raiser), NOT a findByRole(ADMIN)
     *       fan-out. This is a courtesy nudge to the party who must respond, not
     *       an admin alert. (The admin already sees the live countdown on the
     *       dispute page, #23.)</li>
     *   <li>Dedup is a hard flag (nudgeSentAt), NOT the stale-monitor's time
     *       window. The nudge's goal is anti-fatigue — exactly one reminder —
     *       and its clock (responseDeadline) shifts forward on resume, so a
     *       window-dedup off it could re-fire after the jump. The flag is
     *       immune.</li>
     * </ol>
     *
     * <p>DEFERRED disputes are excluded: the response clock is paused during a
     * delivery-hold (the deadline is about to shift on resume), so a midpoint
     * nudge then would be premature.
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 150000)
    public void runDisputeResponseNudgeMonitor() {
        Instant now = Instant.now();

        // Cheap, indexable predicates at the DB: active-but-not-deferred,
        // counterparty hasn't responded, not yet nudged. The midpoint-time test
        // is applied in-Java below (it's computed off responseDeadline with the
        // half-window offset — trivial here, awkward as a derived query).
        List<Dispute> candidates = disputeRepository
                .findByStatusInAndCounterpartyRespondedAtIsNullAndNudgeSentAtIsNull(
                        Set.of(DisputeStatus.OPEN, DisputeStatus.UNDER_REVIEW));

        long halfWindowHours = responseWindowHours / 2;
        List<Long> dueIds = candidates.stream()
                .filter(d -> d.getResponseDeadline() != null)
                // Past the midpoint = now is at/after (deadline − half the window).
                // Computed off the CURRENT responseDeadline, so a deadline that
                // shifted forward on resume moves its own midpoint with it.
                .filter(d -> !now.isBefore(
                        d.getResponseDeadline().minus(halfWindowHours, ChronoUnit.HOURS)))
                .map(Dispute::getId)
                .toList();

        log.info("Dispute response-nudge monitor: {} candidate(s), {} due for a nudge",
                candidates.size(), dueIds.size());

        for (Long disputeId : dueIds) {
            try {
                self.sendResponseNudge(disputeId, now);
            } catch (Exception e) {
                log.error("Failed to send dispute response nudge {}: {}",
                        disputeId, e.getMessage(), e);
            }
        }
    }

    /**
     * Public so it can be invoked via the @Lazy self proxy — each nudge gets its
     * own transaction. Re-checks the gate inside the transaction (the sweep is
     * un-transactional and a state change could have raced it), sets the
     * one-shot flag, and notifies the counterparty. The counterparty is the
     * party who did NOT raise the dispute — derived from raisedBy. This is
     * deliberately NOT the findByRole(ADMIN) fan-out used by the other monitors
     * in this codebase; do not "simplify" it into one.
     */
    @Transactional(rollbackFor = Exception.class)
    public void sendResponseNudge(Long disputeId, Instant now) {
        Dispute d = loadDispute(disputeId);

        // Re-validate everything the sweep filtered on, inside the transaction.
        if (d.getNudgeSentAt() != null) {
            return;  // already nudged (raced another run) — one-shot holds
        }
        if (d.getCounterpartyRespondedAt() != null) {
            return;  // responded since the sweep — no nudge needed
        }
        if (d.getStatus() != DisputeStatus.OPEN
                && d.getStatus() != DisputeStatus.UNDER_REVIEW) {
            return;  // deferred or terminal since the sweep
        }
        if (d.getResponseDeadline() == null) {
            return;  // no window (legacy) — nothing to nudge about
        }
        // Confirm we're genuinely past the midpoint (re-check off current deadline).
        long halfWindowHours = responseWindowHours / 2;
        if (now.isBefore(d.getResponseDeadline().minus(halfWindowHours, ChronoUnit.HOURS))) {
            return;  // deadline shifted out since the sweep — not due yet
        }

        Transaction tx = d.getTransaction();
        // The counterparty is the non-raiser. raisedBy is one party; the other
        // is the buyer or the seller, whichever raisedBy is not.
        User counterparty = tx.getBuyer().getId().equals(d.getRaisedBy().getId())
                ? tx.getSeller() : tx.getBuyer();

        d.setNudgeSentAt(now);
        disputeRepository.save(d);

        log.info("Dispute response nudge sent: disputeId={}, txId={}, counterpartyId={}",
                d.getId(), tx.getId(), counterparty.getId());

        notificationService.createInAppAndEmailNotification(
                counterparty,
                "Please respond to the dispute",
                "Time is running out to respond to the dispute on \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + "). It will be open until "
                        + HOLD_FMT.format(d.getResponseDeadline()) + " (WAT); after that an admin "
                        + "may resolve it in the other party's favour. Add your side, or "
                        + "acknowledge you have no further response, on the transaction page.");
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
        if (!ACTIVE_DISPUTE_STATUSES.contains(dispute.getStatus())) {
            return; // not active — nothing to close
        }
        dispute.setStatus(DisputeStatus.RESOLVED);
        dispute.setOutcome(DisputeOutcome.FAVOUR_SELLER);
        dispute.setResolvedAt(Instant.now());
        dispute.setDeferredUntil(null);
        dispute.setResolutionNotes(
                "Buyer confirmed receipt — dispute closed in the seller's favour.");
        disputeRepository.save(dispute);

        Transaction tx = dispute.getTransaction();
        log.info("Dispute auto-resolved on buyer confirmation: disputeId={}, txId={}",
                dispute.getId(), tx.getId());

        String body = "The dispute on \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                + ") was closed because the buyer confirmed receipt. The transaction is now "
                + "in its inspection window; the seller's funds stay held until the window ends.";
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
                tx, ACTIVE_DISPUTE_STATUSES);
    }

    /**
     * Transaction ids (where the user is a party) with an ACTIVE dispute
     * (OPEN/UNDER_REVIEW/DEFERRED) — for the dashboard "Disputed" overlay (obs
     * 2/3). The active-status set is applied here so callers can't pass the
     * wrong one; it's the same ACTIVE_DISPUTE_STATUSES the detail page's
     * activeDisputeForTransaction uses, so dashboard and detail agree.
     */
    @Transactional(readOnly = true)
    public java.util.Set<Long> transactionIdsWithActiveDispute(User user) {
        return disputeRepository.findTransactionIdsWithDisputeInStatus(
                user, ACTIVE_DISPUTE_STATUSES);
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
            case FAVOUR_SELLER_BAD_RETURN ->
                    "in the seller's favour — the returned item was judged wrong, "
                            + "so the return was rejected";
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

    /**
     * Notify every admin that a dispute needs attention. Disputes were
     * previously invisible to admins — created paths notified only the
     * counterparty (manual) or no one (escalated return) — so the admin had to
     * find them by visiting the queue. Mirrors the findByRole(ADMIN) fan-out the
     * stale-mandated-return monitor already uses.
     */
    private void notifyAdminsOfDispute(Transaction tx, String detail) {
        String body = "A dispute needs review on transaction \"" + tx.getItemTitle()
                + "\" (Transaction ID: " + tx.getId() + "). " + detail
                + " Open the dispute queue to review it.";
        for (User admin : userRepository.findByRole(UserRole.ADMIN)) {
            notificationService.createInAppAndEmailNotification(
                    admin, "Dispute Needs Review", body);
        }
    }

    private void requireAdmin(User user, String action) {
        if (user.getRole() == null || !user.getRole().name().equals("ADMIN")) {
            throw new AccessDeniedException(
                    "Only admins can " + action);
        }
    }
}