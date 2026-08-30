package com.alarina.service;

import com.alarina.controller.dto.CreateTransactionRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.PickupType;

/**
 * Pre-payment lifecycle for transactions: create, cancel, accept, reject,
 * and read. The post-acceptance flow (payment, dispatch, delivery,
 * completion) belongs to EscrowEngineService in Section 4.3.
 */
@Service
public class TransactionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionService.class);

    /**
     * Platform fee rate, applied at creation time as a flat percentage
     * of the agreed amount per thesis §3.10.1 (ESCROW_FEE_RATE = 0.02).
     * Defined here as a class constant rather than in EscrowConstants
     * to keep the calculation co-located with the create flow that
     * applies it; can be moved later if reused elsewhere.
     */
    private static final BigDecimal ESCROW_FEE_RATE = new BigDecimal("0.02");

    private final TransactionRepository transactionRepository;
    private final UserRepository userRepository;
    private final TransactionValidationService validationService;
    private final NotificationService notificationService;
    private final FeeAgreementService feeAgreementService;
    private final ModerationService moderationService;
    private final UserIdentifierResolver userIdentifierResolver;

    /** Cancellation-abuse rule thresholds (rolling 24-hour window). */
    private static final long CANCEL_WARN_THRESHOLD = 5;
    private static final long CANCEL_RESTRICT_THRESHOLD = 10;
    private static final long CANCEL_RESTRICTION_HOURS = 24;

    public TransactionService(TransactionRepository transactionRepository,
                              UserRepository userRepository,
                              TransactionValidationService validationService,
                              NotificationService notificationService,
                              FeeAgreementService feeAgreementService,
                              ModerationService moderationService,
                              UserIdentifierResolver userIdentifierResolver) {
        this.transactionRepository = transactionRepository;
        this.userRepository = userRepository;
        this.validationService = validationService;
        this.notificationService = notificationService;
        this.feeAgreementService = feeAgreementService;
        this.moderationService = moderationService;
        this.userIdentifierResolver = userIdentifierResolver;
    }

    /**
     * Buyer-facing create: the seller is identified by the email or phone the
     * buyer searched for (request.sellerIdentifier), not a seller account id —
     * the buyer never sees the seller directory. Resolves that identifier to a
     * verified, eligible seller HERE — the authoritative re-resolve — so a
     * tampered hidden field on the form can never bind a non-seller: whatever
     * the client sent, the server re-checks it against the same eligibility the
     * search used. On no match the error is attached to the identifier field.
     * Then delegates to the core overload below, which both entry points share.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction createTransaction(User buyer, CreateTransactionRequest request) {
        User seller = userIdentifierResolver.resolveVerifiedSellerOrNull(request.sellerIdentifier());
        if (seller == null) {
            throw EntityValidationException.forField("sellerIdentifier",
                    "That seller could not be found, or is not available for a new "
                            + "transaction. Check the exact email or phone number.");
        }
        return createTransaction(buyer, seller, request);
    }

    /**
     * Core create: creates a new transaction in INITIATED state between two
     * already-resolved parties. Used by the buyer flow (via the identifier
     * wrapper above) and by invite acceptance (which already holds the accepter
     * as the seller, so it needs no identifier round-trip). Both parties are
     * re-loaded as managed entities here, so every caller gets the same
     * guarantee regardless of what it passes; the request's sellerIdentifier is
     * NOT read on this path — the seller is the argument.
     *
     * <p>All preconditions (amount range, KYC, no self-trade, neither party
     * blocked) are checked before the row is written. The escrow fee (2% of
     * agreed amount) is computed once at creation and persisted with the
     * transaction so the buyer's obligation at funding time is fixed regardless
     * of any future fee-rate policy change.
     *
     * <p>For LOCAL_DISPATCH transactions, the transaction is created with both
     * consent flags false; the Mutual Consent Requirement must be satisfied
     * through the consent flow (built in a follow-up task) before fundEscrow
     * will permit payment per thesis §3.10.1.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction createTransaction(User buyer, User sellerParam, CreateTransactionRequest request) {
        User managedBuyer = userRepository.findById(buyer.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "Buyer not found: " + buyer.getId()));

        User seller = userRepository.findById(sellerParam.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "Seller not found: " + sellerParam.getId()));

        validationService.validateAll(managedBuyer, seller, request.agreedAmount());

        // A delivery address is required for shipped modes (the seller needs
        // somewhere to send the item); PICKUP is collected in person.
        String deliveryAddress = (request.deliveryAddress() != null && !request.deliveryAddress().isBlank())
                ? request.deliveryAddress().trim() : null;
        if (request.deliveryMode() != DeliveryMode.PICKUP && deliveryAddress == null) {
            throw EntityValidationException.forField("deliveryAddress",
                    "A delivery address is required for courier and local-dispatch deliveries.");
        }

        // Pickup split (structured capture only): a PICKUP transaction must
        // carry both the pickup type (STORE/MEETUP) and the pickup location —
        // the category is captured at creation because it can't be recovered
        // later from a free-text address. Non-PICKUP modes carry neither:
        // stray values are silently dropped (the form disables these fields
        // for other modes, so anything arriving here is a crafted POST or a
        // UI bug, not a user to strand — same tolerance as the address
        // handling above). Null stays legal only on pre-split PICKUP rows.
        String pickupLocation = (request.pickupLocation() != null
                && !request.pickupLocation().isBlank())
                ? request.pickupLocation().trim() : null;
        PickupType pickupType = request.pickupType();
        if (request.deliveryMode() == DeliveryMode.PICKUP) {
            if (pickupType == null) {
                throw EntityValidationException.forField("pickupType",
                        "Select how the item will be collected — at the seller's store, or at "
                                + "an agreed meeting place.");
            }
            if (pickupLocation == null) {
                throw EntityValidationException.forField("pickupLocation",
                        "A pickup location is required — the store address, or the meeting "
                                + "place you've agreed.");
            }
        } else {
            pickupType = null;
            pickupLocation = null;
        }

        BigDecimal escrowFee = request.agreedAmount()
                .multiply(ESCROW_FEE_RATE)
                .setScale(2, RoundingMode.HALF_UP);

        Transaction tx = new Transaction();
        tx.setBuyer(managedBuyer);
        tx.setSeller(seller);
        tx.setItemTitle(request.itemTitle());
        tx.setItemDescription(request.itemDescription());
        tx.setAgreedAmount(request.agreedAmount());
        tx.setEscrowFee(escrowFee);
        tx.setDeliveryMode(request.deliveryMode());
        tx.setDeliveryDeadline(request.deliveryDeadline());
        tx.setDeliveryAddress(deliveryAddress);
        tx.setPickupType(pickupType);
        tx.setPickupLocation(pickupLocation);
        tx.setStatus(TransactionStatus.INITIATED);

        Transaction saved = transactionRepository.save(tx);
        log.info("Transaction created: id={}, buyerId={}, sellerId={}, amount={}, fee={}, deadline={}",
                saved.getId(), managedBuyer.getId(), seller.getId(),
                saved.getAgreedAmount(), saved.getEscrowFee(), saved.getDeliveryDeadline());

        // Record bilateral fee-agreement skeleton — buyer agreed by creating;
        // seller consent will be set when they accept the transaction.
        feeAgreementService.createFeeAgreement(saved);

        notificationService.createInAppAndEmailNotification(
                seller,
                "New Transaction Request",
                String.format(
                        "%s has requested a transaction for \"%s\" at NGN %s. "
                                + "Accept or reject in your dashboard.",
                        managedBuyer.getFullName(),
                        request.itemTitle(),
                        request.agreedAmount()));

        return saved;
    }

    @Transactional(readOnly = true)
    public Transaction findById(Long txId, User viewer) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        if (!isParticipantOrAdmin(viewer, tx)) {
            throw new AccessDeniedException(
                    "Not authorized to view transaction " + txId);
        }
        return tx;
    }

    @Transactional(readOnly = true)
    public List<Transaction> findForUser(User user) {
        return transactionRepository.findByBuyerOrSeller(user);
    }

    /**
     * Unilateral cancellation of a pre-funding transaction.
     *
     * <p>INITIATED: only the buyer may cancel — the seller's pre-acceptance
     * exit is Reject. ACCEPTED: either party may cancel, because the deal is
     * agreed but no escrow is funded yet, so there is no money to move and no
     * reason to strand an accepted-but-never-funded row. From PAID onwards the
     * escrow holds the buyer's money, so cancellation goes through the mutual
     * cancellation-request flow (CancellationService) or a dispute.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction cancelTransaction(Long txId, User canceller, String reason) {
        Transaction tx = findById(txId, canceller);

        boolean isBuyer = tx.getBuyer().getId().equals(canceller.getId());
        boolean isSeller = tx.getSeller().getId().equals(canceller.getId());
        if (!isBuyer && !isSeller) {
            throw new AccessDeniedException(
                    "Only the buyer or seller can cancel a transaction");
        }

        TransactionStatus status = tx.getStatus();
        if (status == TransactionStatus.INITIATED) {
            if (!isBuyer) {
                throw new AccessDeniedException(
                        "Only the buyer can cancel a transaction before it is accepted. "
                                + "As the seller, use Reject instead.");
            }
        } else if (status != TransactionStatus.ACCEPTED) {
            throw new InvalidStateException(
                    "A transaction can only be cancelled before it is funded (while "
                            + "INITIATED or ACCEPTED). Current: " + status);
        }

        // obs 10: an ACCEPTED cancel (either party) must carry a reason; a
        // buyer's pre-acceptance (INITIATED) cancel needs none.
        String trimmedReason = (reason != null && !reason.isBlank()) ? reason.trim() : null;
        if (status == TransactionStatus.ACCEPTED && trimmedReason == null) {
            throw new EntityValidationException(
                    "Please give a reason for cancelling this transaction.");
        }

        tx.setStatus(TransactionStatus.CANCELLED);
        if (trimmedReason != null) {
            tx.setCancellationReason(trimmedReason);
        }
        // Cancellation-abuse rule: record WHO cancelled and when, so the
        // rolling-window count has something to count. Without this the row
        // only knows it was cancelled, not by whom.
        tx.setCancelledBy(canceller);
        tx.setCancelledAt(Instant.now());
        Transaction saved = transactionRepository.save(tx);

        // Thresholds fire on the exact crossing, so cancels 6..9 don't each
        // re-warn and 11+ don't re-restrict. Counted AFTER this cancel is saved,
        // so the count includes it.
        applyCancellationAbuseRule(canceller);

        User counterparty = isBuyer ? tx.getSeller() : tx.getBuyer();
        String actor = isBuyer ? "buyer" : "seller";
        String body = "The " + actor + " cancelled transaction \"" + tx.getItemTitle()
                + "\" (Transaction ID: " + tx.getId() + ")"
                + (trimmedReason != null ? " — \"" + trimmedReason + "\"" : "") + ".";
        notificationService.createInAppAndEmailNotification(
                counterparty, "Transaction Cancelled", body);
        return saved;
    }

    /**
     * The cancellation-abuse rule: too many unilateral pre-funding cancels in a
     * rolling 24 hours is treated as churn, because that path is free and needs
     * no counterparty consent (unlike a funded cancellation, which is bilateral
     * and self-limiting).
     *
     * <p>At exactly 5 cancels: an automatic warning. At exactly 10: an automatic
     * 24-hour restriction from starting or ACCEPTING new transactions. Both fire
     * only on the exact crossing, so 6-9 don't re-warn and 11+ don't re-restrict
     * (they are already restricted; piling on is punitive without purpose, and an
     * admin can escalate by hand if needed).
     *
     * <p>A restricted user can still cancel their EXISTING deals — the
     * restriction only blocks NEW ones. That is deliberate: they must be able to
     * wind down what they already started.
     *
     * <p>The restriction reuses the admin machinery exactly: the same gates
     * enforce it, the same banner explains it, it appears in the same moderation
     * history (attributed as automatic, not to a human), and it auto-expires
     * because "currently restricted" is derived from the timestamp.
     */
    private void applyCancellationAbuseRule(User canceller) {
        Instant windowStart = Instant.now().minus(24, ChronoUnit.HOURS);
        long cancels = transactionRepository
                .countByCancelledByAndCancelledAtAfter(canceller, windowStart);

        if (cancels == CANCEL_WARN_THRESHOLD) {
            moderationService.systemWarnUser(canceller,
                    "You have cancelled " + CANCEL_WARN_THRESHOLD + " transactions in the last "
                            + "24 hours. Repeated cancellations disrupt other users.");
        } else if (cancels == CANCEL_RESTRICT_THRESHOLD) {
            moderationService.systemRestrictUser(canceller,
                    Instant.now().plus(CANCEL_RESTRICTION_HOURS, ChronoUnit.HOURS),
                    "You have cancelled " + CANCEL_RESTRICT_THRESHOLD + " transactions in the "
                            + "last 24 hours.");
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public Transaction acceptTransaction(Long txId, User accepter) {
        Transaction tx = findById(txId, accepter);

        if (!tx.getSeller().getId().equals(accepter.getId())) {
            throw new AccessDeniedException(
                    "Only the seller can accept a transaction");
        }
        String acceptBlock = moderationService.currentlyBlockedReason(accepter);
        if (acceptBlock != null) {
            throw new InvalidStateException(
                    "You can't accept new transactions right now. " + acceptBlock);
        }
        if (tx.getStatus() != TransactionStatus.INITIATED) {
            throw new InvalidStateException(
                    "Transaction can only be accepted from INITIATED state. Current: "
                            + tx.getStatus());
        }
        // LOCAL_DISPATCH: the seller must consent before accepting — gated in the
        // UI (disabled Accept button) and enforced here so it can't be bypassed.
        if (tx.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH
                && !tx.isSellerDispatchConsented()) {
            throw new InvalidStateException(
                    "You must consent to Local Dispatch before accepting this transaction.");
        }

        // Payout gate: a seller must have a verified payout account (a Paystack
        // transfer-recipient code, created only after they resolve and confirm
        // their bank account) before they can accept — so there is a valid payout
        // destination in place before the deal progresses. This is the real gate;
        // the controllers pre-empt it with a friendly redirect to the Payout
        // Account page, and the invite-accept path inherits it by delegation.
        // Placed after the authorization and state checks so it never reveals a
        // seller's payout state to anyone but the seller, on an acceptable deal.
        if (accepter.getPaystackRecipientCode() == null) {
            throw new InvalidStateException(
                    "You must set up your payout account before you can accept a transaction. "
                            + "Add and verify your bank account, then try again.");
        }

        tx.setStatus(TransactionStatus.ACCEPTED);
        tx.setAcceptedAt(Instant.now());
        Transaction saved = transactionRepository.save(tx);

        feeAgreementService.recordSellerConsent(saved);

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(),
                "Transaction Accepted",
                "The seller accepted transaction \"" + tx.getItemTitle()
                        + "\" (Transaction ID: " + tx.getId() + "). Fund the escrow to proceed — once you do, "
                        + "the seller is notified to dispatch the item.");
        return saved;
    }

    @Transactional(rollbackFor = Exception.class)
    public Transaction rejectTransaction(Long txId, User rejecter, String reason) {
        Transaction tx = findById(txId, rejecter);

        if (!tx.getSeller().getId().equals(rejecter.getId())) {
            throw new AccessDeniedException(
                    "Only the seller can reject a transaction");
        }
        if (tx.getStatus() != TransactionStatus.INITIATED) {
            throw new InvalidStateException(
                    "Transaction can only be rejected from INITIATED state. Current: "
                            + tx.getStatus());
        }

        tx.setStatus(TransactionStatus.REJECTED);
        Transaction saved = transactionRepository.save(tx);

        StringBuilder body = new StringBuilder("The seller rejected transaction \"")
                .append(tx.getItemTitle())
                .append("\" (#")
                .append(tx.getId())
                .append(").");
        if (reason != null && !reason.isBlank()) {
            body.append(" Reason: ").append(reason);
        }

        notificationService.createInAppAndEmailNotification(
                tx.getBuyer(), "Transaction Rejected", body.toString());
        return saved;
    }


    /**
     * Buyer records their consent to the Local Dispatch delivery mode.
     * The buyer chose LOCAL_DISPATCH at creation; this is their explicit
     * confirmation that they accept the informal-logistics route, which
     * (together with the seller's consent) is required before dispatch.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction recordBuyerDispatchConsent(Long txId, User buyer) {
        Transaction tx = findById(txId, buyer);
        if (!tx.getBuyer().getId().equals(buyer.getId())) {
            throw new AccessDeniedException("Only the buyer can record buyer consent");
        }
        return recordConsent(tx, true);
    }

    /**
     * Seller records their consent to the Local Dispatch delivery mode.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction recordSellerDispatchConsent(Long txId, User seller) {
        Transaction tx = findById(txId, seller);
        if (!tx.getSeller().getId().equals(seller.getId())) {
            throw new AccessDeniedException("Only the seller can record seller consent");
        }
        return recordConsent(tx, false);
    }

    /**
     * Shared consent recording. Validates that this is a Local Dispatch
     * transaction sitting in the consent window (ACCEPTED or PAID — after
     * the deal is agreed, before dispatch), flips the relevant flag, and —
     * when the second party consents — stamps consentRecordedAt once and
     * notifies both parties that dispatch is unlocked. Idempotent: a repeat
     * consent after completion is a no-op.
     */
    private Transaction recordConsent(Transaction tx, boolean isBuyer) {
        if (tx.getDeliveryMode() != DeliveryMode.LOCAL_DISPATCH) {
            throw new InvalidStateException(
                    "Mutual consent applies only to Local Dispatch transactions.");
        }
        if (tx.getStatus() != TransactionStatus.INITIATED
                && tx.getStatus() != TransactionStatus.ACCEPTED
                && tx.getStatus() != TransactionStatus.PAID) {
            throw new InvalidStateException(
                    "Consent can only be recorded before dispatch. Current: " + tx.getStatus());
        }

        if (tx.isBuyerDispatchConsented() && tx.isSellerDispatchConsented()) {
            return tx; // already complete — nothing to do
        }

        if (isBuyer) {
            tx.setBuyerDispatchConsented(true);
        } else {
            tx.setSellerDispatchConsented(true);
        }

        boolean nowComplete = tx.isBuyerDispatchConsented() && tx.isSellerDispatchConsented();
        if (nowComplete && tx.getConsentRecordedAt() == null) {
            tx.setConsentRecordedAt(Instant.now());
        }

        Transaction saved = transactionRepository.save(tx);
        // No notification here: consent is a self-service unlock that gates the
        // seller's Accept and the buyer's Fund actions. The "Transaction Accepted"
        // and "Payment Received" notifications carry the meaningful signals.
        return saved;
    }

    private boolean isParticipantOrAdmin(User viewer, Transaction tx) {
        if (viewer.getRole() == UserRole.ADMIN) return true;
        return viewer.getId().equals(tx.getBuyer().getId())
                || viewer.getId().equals(tx.getSeller().getId());
    }
}