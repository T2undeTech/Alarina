package com.alarina.service;

import com.alarina.config.EscrowConstants;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.CancellationRequest;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.CancellationDecision;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.repository.CancellationRequestRepository;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.TransactionRepository;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mutual cancellation of a funded transaction — a clean, no-fault exit
 * distinct from a dispute. Either party may request cancellation while the
 * transaction is PAID; the counterparty accepts (the buyer is refunded in
 * full and the transaction is CANCELLED) or declines (the requester's only
 * remaining lever is a dispute). The requester may withdraw a pending
 * request before the counterparty acts.
 *
 * <p>Scope is deliberately PAID-only. ACCEPTED transactions hold no escrow
 * and carry no real cost, so they take a plain unilateral cancel instead of
 * this request flow; from DISPATCHED onwards the item is in transit, so a
 * dispute is the only route.
 *
 * <p>A PENDING request freezes the transaction and is mutually exclusive
 * with disputes. One half of that gate lives here (an active dispute blocks
 * a request); the dispatch-block and the dispute-side block are enforced at
 * those entry points.
 *
 * <p>Refund semantics mirror a dispute resolved in the buyer's favour: the
 * escrow is flipped to REFUNDED. No fee rows are written (completion never
 * runs), so the platform retains nothing and the buyer is made whole for the
 * full amount paid (agreed amount + the 1% buyer fee). The actual gateway
 * reversal of the full charge is wired in Phase 7, as for dispute refunds.
 */
@Service
public class CancellationService {

    private static final Logger log = LoggerFactory.getLogger(CancellationService.class);

    private final CancellationRequestRepository cancellationRequestRepository;
    private final TransactionRepository transactionRepository;
    private final EscrowRecordRepository escrowRecordRepository;
    private final TransactionFeeService transactionFeeService;
    private final DisputeService disputeService;
    private final NotificationService notificationService;
    private final RefundService refundService;

    /**
     * Self-injection (via @Lazy to break the construction cycle) lets the
     * scheduled monitor invoke {@link #autoDeclineExpired(Long)} through
     * Spring's proxy, giving each auto-decline its own @Transactional
     * boundary so one failure can't roll back the rest.
     */
    private final CancellationService self;

    public CancellationService(CancellationRequestRepository cancellationRequestRepository,
                               TransactionRepository transactionRepository,
                               EscrowRecordRepository escrowRecordRepository,
                               TransactionFeeService transactionFeeService,
                               DisputeService disputeService,
                               NotificationService notificationService,
                               RefundService refundService,
                               @Lazy CancellationService self) {
        this.cancellationRequestRepository = cancellationRequestRepository;
        this.transactionRepository = transactionRepository;
        this.escrowRecordRepository = escrowRecordRepository;
        this.transactionFeeService = transactionFeeService;
        this.disputeService = disputeService;
        this.notificationService = notificationService;
        this.refundService = refundService;
        this.self = self;
    }

    // ── Raise a request: PAID only ──────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public CancellationRequest requestCancellation(Long txId, User requester, String reason) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        User counterparty = requirePartyAndGetCounterparty(tx, requester);

        if (tx.getStatus() != TransactionStatus.PAID) {
            throw new InvalidStateException(
                    "A cancellation request can only be raised while the transaction is "
                            + "funded (PAID). Current: " + tx.getStatus());
        }
        // Mutually exclusive with disputes: no request while a dispute is active.
        if (disputeService.activeDisputeForTransaction(tx).isPresent()) {
            throw new InvalidStateException(
                    "This transaction is under dispute; resolve the dispute before "
                            + "requesting a cancellation.");
        }
        // Only one open request at a time.
        if (cancellationRequestRepository.existsByTransactionAndDecision(
                tx, CancellationDecision.PENDING)) {
            throw new InvalidStateException(
                    "There is already a pending cancellation request on this transaction.");
        }
        // One request per requester over the transaction's lifetime.
        if (cancellationRequestRepository.existsByTransactionIdAndRequesterId(
                txId, requester.getId())) {
            throw new InvalidStateException(
                    "You have already made a cancellation request on this transaction. "
                            + "If you still want out, you can raise a dispute.");
        }

        if (reason == null || reason.isBlank()) {
            throw new EntityValidationException(
                    "Please give a reason for the cancellation request.");
        }

        CancellationRequest request = new CancellationRequest();
        request.setTransaction(tx);
        request.setRequester(requester);
        request.setRequestReason(reason.trim());
        CancellationRequest saved = cancellationRequestRepository.save(request);

        log.info("Cancellation requested: requestId={}, txId={}, requesterId={}",
                saved.getId(), txId, requester.getId());

        notificationService.createInAppAndEmailNotification(
                counterparty,
                "Cancellation Requested",
                requester.getFullName() + " has requested to cancel \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + ") — \"" + reason.trim() + "\". Accept to cancel "
                        + "the transaction and refund the buyer in full, or decline; if you "
                        + "decline, the other party can raise a dispute for admin review.");

        return saved;
    }

    // ── Accept: full refund + CANCELLED ─────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public CancellationRequest acceptCancellation(Long txId, User decider) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        CancellationRequest request = requirePendingRequest(tx);
        requireCounterparty(tx, request, decider,
                "Only the other party can accept a cancellation request "
                        + "(the requester can withdraw it instead).");

        if (tx.getStatus() != TransactionStatus.PAID) {
            throw new InvalidStateException(
                    "Only a funded (PAID) transaction can be cancelled by agreement. "
                            + "Current: " + tx.getStatus());
        }

        Instant now = Instant.now();

        // Refund mirrors a dispute resolved FAVOUR_BUYER: flip the escrow to
        // REFUNDED. No fee rows are written, so the platform keeps nothing and
        // the buyer is made whole for the full amount paid.
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId())
                .orElseThrow(() -> new IllegalStateException(
                        "No escrow record for transaction " + tx.getId()));
        escrow.setStatus(EscrowStatus.REFUNDED);
        escrow.setRefundedAt(now);
        escrowRecordRepository.save(escrow);

        tx.setStatus(TransactionStatus.CANCELLED);
        transactionRepository.save(tx);

        request.setDecision(CancellationDecision.ACCEPTED);
        request.setDecidedAt(now);
        cancellationRequestRepository.save(request);

        // Full amount the buyer paid in: agreed amount + the 1% buyer fee.
        BigDecimal buyerFee = transactionFeeService.calculateBuyerFee(tx.getAgreedAmount());
        BigDecimal fullRefund = tx.getAgreedAmount().add(buyerFee);

        refundService.recordRefundFor(tx, fullRefund,
                "Cancellation accepted by mutual agreement — full refund to the buyer.");

        log.info("Cancellation accepted: requestId={}, txId={}, deciderId={}, fullRefund={}",
                request.getId(), txId, decider.getId(), fullRefund);

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Cancellation Accepted",
                "Transaction \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + ") has been "
                        + "cancelled by mutual agreement. You have been refunded in full: NGN "
                        + fullRefund + ".");
        notificationService.createInAppAndEmailNotification(
                tx.getSeller(),
                "Cancellation Accepted",
                "Transaction \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + ") has been "
                        + "cancelled by mutual agreement. The buyer has been refunded in full "
                        + "and you are released from the obligation to deliver.");

        return request;
    }

    // ── Decline: requester must escalate to dispute ─────────────────────

    @Transactional(rollbackFor = Exception.class)
    public CancellationRequest declineCancellation(Long txId, User decider, String reason) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        CancellationRequest request = requirePendingRequest(tx);
        requireCounterparty(tx, request, decider,
                "Only the other party can decline a cancellation request.");

        if (reason == null || reason.isBlank()) {
            throw new EntityValidationException(
                    "Please give a reason for declining the cancellation request.");
        }

        Instant now = Instant.now();
        String trimmedReason = reason.trim();

        request.setDecision(CancellationDecision.DECLINED);
        request.setDecidedAt(now);
        request.setDecisionReason(trimmedReason);
        cancellationRequestRepository.save(request);

        // No escrow change — the transaction stays PAID and the freeze lifts.
        log.info("Cancellation declined: requestId={}, txId={}, deciderId={}",
                request.getId(), txId, decider.getId());

        String body = "Your request to cancel \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                + ") was declined"
                + (trimmedReason != null ? " — \"" + trimmedReason + "\"" : "")
                + ". If you still want to call off the deal, you can raise a dispute for "
                + "admin review.";
        notificationService.createInAppAndEmailNotification(
                request.getRequester(), "Cancellation Declined", body);

        return request;
    }

    // ── Withdraw: requester pulls their own request ─────────────────────

    @Transactional(rollbackFor = Exception.class)
    public CancellationRequest withdrawCancellation(Long txId, User requester) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        CancellationRequest request = requirePendingRequest(tx);
        if (!request.getRequester().getId().equals(requester.getId())) {
            throw new AccessDeniedException(
                    "Only the requester can withdraw a cancellation request.");
        }

        Instant now = Instant.now();
        request.setDecision(CancellationDecision.WITHDRAWN);
        request.setDecidedAt(now);
        cancellationRequestRepository.save(request);

        // No escrow change — the transaction stays PAID and the freeze lifts.
        log.info("Cancellation withdrawn: requestId={}, txId={}, requesterId={}",
                request.getId(), txId, requester.getId());

        User counterparty = otherParty(tx, requester);
        notificationService.createInAppNotification(
                counterparty,
                "Cancellation Withdrawn",
                requester.getFullName() + " withdrew the request to cancel \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                        + "). The transaction continues as normal.");

        return request;
    }

    // ── Read helpers for the detail pages and the gates ─────────────────

    /**
     * The current PENDING request on a transaction, if any, with the
     * requester eagerly loaded for rendering on the detail pages.
     */
    @Transactional(readOnly = true)
    public Optional<CancellationRequest> findPendingForTransaction(Transaction tx) {
        return cancellationRequestRepository
                .findFirstByTransactionAndDecisionOrderByRequestedAtDesc(
                        tx, CancellationDecision.PENDING);
    }

    /**
     * Whether a PENDING cancellation request exists — the freeze signal used
     * by the dispatch and dispute entry points.
     */
    @Transactional(readOnly = true)
    public boolean hasPendingRequest(Transaction tx) {
        return cancellationRequestRepository.existsByTransactionAndDecision(
                tx, CancellationDecision.PENDING);
    }

    /**
     * Whether the given user may raise a cancellation request right now —
     * drives the "Request cancellation" button. True only while the
     * transaction is funded (PAID), no dispute is active, no request is
     * pending, and this user has not already used their one request on this
     * transaction. The throwing checks in {@link #requestCancellation} remain
     * the authority; this is the matching read-only predicate.
     */
    @Transactional(readOnly = true)
    public boolean canRequestCancellation(Transaction tx, User user) {
        boolean isParty = tx.getBuyer().getId().equals(user.getId())
                || tx.getSeller().getId().equals(user.getId());
        if (!isParty) {
            return false;
        }
        return tx.getStatus() == TransactionStatus.PAID
                && disputeService.activeDisputeForTransaction(tx).isEmpty()
                && !cancellationRequestRepository.existsByTransactionAndDecision(
                tx, CancellationDecision.PENDING)
                && !cancellationRequestRepository.existsByTransactionIdAndRequesterId(
                tx.getId(), user.getId());
    }

    /**
     * The requester's most recent request on a transaction, but only if it was
     * DECLINED — used to show "your request was declined — reason" on their
     * detail page after it's no longer pending (obs 10). With the one-request-
     * per-requester rule, this is simply their single request.
     */
    @Transactional(readOnly = true)
    public Optional<CancellationRequest> latestDeclinedRequestByRequester(Transaction tx, User requester) {
        return cancellationRequestRepository
                .findFirstByTransactionAndRequesterOrderByRequestedAtDesc(tx, requester)
                .filter(r -> r.getDecision() == CancellationDecision.DECLINED);
    }

    // ── Internal guards ─────────────────────────────────────────────────

    private CancellationRequest requirePendingRequest(Transaction tx) {
        return cancellationRequestRepository
                .findFirstByTransactionAndDecisionOrderByRequestedAtDesc(
                        tx, CancellationDecision.PENDING)
                .orElseThrow(() -> new InvalidStateException(
                        "There is no pending cancellation request on this transaction."));
    }

    private User requirePartyAndGetCounterparty(Transaction tx, User user) {
        if (tx.getBuyer().getId().equals(user.getId())) {
            return tx.getSeller();
        }
        if (tx.getSeller().getId().equals(user.getId())) {
            return tx.getBuyer();
        }
        throw new AccessDeniedException(
                "Only the buyer or seller can act on this transaction's cancellation.");
    }

    private void requireCounterparty(Transaction tx, CancellationRequest request,
                                     User decider, String message) {
        boolean isParty = tx.getBuyer().getId().equals(decider.getId())
                || tx.getSeller().getId().equals(decider.getId());
        if (!isParty) {
            throw new AccessDeniedException(
                    "Only the buyer or seller can act on this cancellation request.");
        }
        if (request.getRequester().getId().equals(decider.getId())) {
            throw new AccessDeniedException(message);
        }
    }

    private User otherParty(Transaction tx, User user) {
        return tx.getBuyer().getId().equals(user.getId()) ? tx.getSeller() : tx.getBuyer();
    }

    // ── Scheduled auto-decline monitor ──────────────────────────────────

    /**
     * Runs every {@link EscrowConstants#MONITOR_INTERVAL_MS}. Auto-declines
     * any cancellation request still PENDING after
     * {@link EscrowConstants#CANCELLATION_RESPONSE_WINDOW_HOURS} hours, so a
     * silent counterparty can't freeze the transaction indefinitely. Each
     * request is auto-declined in its own @Transactional boundary (via
     * self-injection) so one failure doesn't roll back the others.
     */
    @Scheduled(fixedRateString = "#{T(com.alarina.config.EscrowConstants).MONITOR_INTERVAL_MS}",
            initialDelay = 60000)
    public void runCancellationRequestMonitor() {
        Instant cutoff = Instant.now().minus(
                EscrowConstants.CANCELLATION_RESPONSE_WINDOW_HOURS, ChronoUnit.HOURS);

        List<Long> expiredIds = cancellationRequestRepository
                .findByDecision(CancellationDecision.PENDING)
                .stream()
                .filter(request -> request.getRequestedAt().isBefore(cutoff))
                .map(CancellationRequest::getId)
                .toList();

        log.info("Cancellation auto-decline monitor: {} pending request(s) past the response window",
                expiredIds.size());

        for (Long requestId : expiredIds) {
            try {
                self.autoDeclineExpired(requestId);
            } catch (Exception e) {
                log.error("Failed to auto-decline cancellation request {}: {}",
                        requestId, e.getMessage(), e);
            }
        }
    }

    /**
     * Auto-declines a single expired request in its own transaction.
     * Re-fetches and re-checks PENDING, so a manual accept / decline /
     * withdraw that landed between the sweep and here makes this a safe
     * no-op. Writes only the request — like a manual decline, the
     * transaction stays PAID and the freeze lifts, leaving the requester
     * free to raise a dispute.
     */
    @Transactional(rollbackFor = Exception.class)
    public void autoDeclineExpired(Long requestId) {
        CancellationRequest request = cancellationRequestRepository.findById(requestId)
                .orElse(null);
        if (request == null || request.getDecision() != CancellationDecision.PENDING) {
            return;
        }

        Instant now = Instant.now();
        request.setDecision(CancellationDecision.AUTO_DECLINED);
        request.setDecidedAt(now);
        cancellationRequestRepository.save(request);

        Transaction tx = request.getTransaction();
        User requester = request.getRequester();

        log.info("Cancellation auto-declined: requestId={}, txId={}, requesterId={}",
                request.getId(), tx.getId(), requester.getId());

        notificationService.createInAppAndEmailNotification(
                requester,
                "Cancellation Request Expired",
                "Your request to cancel \"" + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId()
                        + ") expired after " + EscrowConstants.CANCELLATION_RESPONSE_WINDOW_HOURS
                        + " hours without a response and has been automatically declined. The "
                        + "transaction continues; if you still want to call off the deal, you "
                        + "can raise a dispute for admin review.");
    }
}