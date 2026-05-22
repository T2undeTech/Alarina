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
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Pre-payment lifecycle for transactions: create, cancel, accept, reject,
 * and read. The post-acceptance flow (payment, dispatch, delivery,
 * completion) belongs to EscrowEngineService in 4.3h.
 */
@Service
public class TransactionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionService.class);

    private final TransactionRepository transactionRepository;
    private final UserRepository userRepository;
    private final TransactionValidationService validationService;
    private final NotificationService notificationService;
    private final FeeAgreementService feeAgreementService;

    public TransactionService(TransactionRepository transactionRepository,
                              UserRepository userRepository,
                              TransactionValidationService validationService,
                              NotificationService notificationService,
                              FeeAgreementService feeAgreementService) {
        this.transactionRepository = transactionRepository;
        this.userRepository = userRepository;
        this.validationService = validationService;
        this.notificationService = notificationService;
        this.feeAgreementService = feeAgreementService;
    }

    /**
     * Create a new transaction in INITIATED state. The buyer parameter
     * comes from the authenticated principal; the seller is loaded from
     * the request's sellerId. All preconditions (amount range, KYC, soft
     * block, no self-trade) are checked before the row is written.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction createTransaction(User buyer, CreateTransactionRequest request) {
        User managedBuyer = userRepository.findById(buyer.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "Buyer not found: " + buyer.getId()));

        User seller = userRepository.findById(request.sellerId())
                .orElseThrow(() -> new EntityValidationException(
                        "Seller not found: " + request.sellerId()));

        validationService.validateAll(managedBuyer, seller, request.agreedAmount());

        Transaction tx = new Transaction();
        tx.setBuyer(managedBuyer);
        tx.setSeller(seller);
        tx.setItemTitle(request.itemTitle());
        tx.setItemDescription(request.itemDescription());
        tx.setAgreedAmount(request.agreedAmount());
        tx.setDeliveryMode(request.deliveryMode());
        tx.setStatus(TransactionStatus.INITIATED);

        Transaction saved = transactionRepository.save(tx);
        log.info("Transaction created: id={}, buyerId={}, sellerId={}, amount={}",
                saved.getId(), managedBuyer.getId(), seller.getId(), saved.getAgreedAmount());

        // Record bilateral consent skeleton — buyer agreed by creating;
        // seller consent will be set when they accept the transaction.
        feeAgreementService.createFeeAgreement(saved);

        notificationService.createInAppNotification(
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

    /**
     * Load a transaction by ID, refusing if the viewer is neither party
     * nor an admin.
     */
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

    /**
     * All transactions where the given user is buyer or seller.
     */
    @Transactional(readOnly = true)
    public List<Transaction> findForUser(User user) {
        return transactionRepository.findByBuyerOrSeller(user);
    }

    /**
     * Buyer cancels a transaction that's still in INITIATED state.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction cancelTransaction(Long txId, User canceller) {
        Transaction tx = findById(txId, canceller);

        if (!tx.getBuyer().getId().equals(canceller.getId())) {
            throw new AccessDeniedException(
                    "Only the buyer can cancel a transaction");
        }
        if (tx.getStatus() != TransactionStatus.INITIATED) {
            throw new InvalidStateException(
                    "Transaction can only be cancelled from INITIATED state. Current: "
                            + tx.getStatus());
        }

        tx.setStatus(TransactionStatus.CANCELLED);
        Transaction saved = transactionRepository.save(tx);

        notificationService.createInAppNotification(
                tx.getSeller(),
                "Transaction Cancelled",
                "The buyer cancelled transaction \"" + tx.getItemTitle()
                        + "\" (#" + tx.getId() + ").");
        return saved;
    }

    /**
     * Seller accepts a transaction. Records acceptedAt timestamp and
     * notifies the buyer that they can fund escrow next.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction acceptTransaction(Long txId, User accepter) {
        Transaction tx = findById(txId, accepter);

        if (!tx.getSeller().getId().equals(accepter.getId())) {
            throw new AccessDeniedException(
                    "Only the seller can accept a transaction");
        }
        if (tx.getStatus() != TransactionStatus.INITIATED) {
            throw new InvalidStateException(
                    "Transaction can only be accepted from INITIATED state. Current: "
                            + tx.getStatus());
        }

        tx.setStatus(TransactionStatus.ACCEPTED);
        tx.setAcceptedAt(Instant.now());
        Transaction saved = transactionRepository.save(tx);

        // Record seller's bilateral consent to the fee agreement
        feeAgreementService.recordSellerConsent(saved);

        notificationService.createInAppNotification(
                tx.getBuyer(),
                "Transaction Accepted",
                "The seller accepted transaction \"" + tx.getItemTitle()
                        + "\" (#" + tx.getId() + "). You can now fund the escrow.");
        return saved;
    }

    /**
     * Seller rejects a transaction with an optional reason.
     */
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

        notificationService.createInAppNotification(
                tx.getBuyer(), "Transaction Rejected", body.toString());
        return saved;
    }

    // ── Helpers ─────────────────────────────────────────────────────────

    private boolean isParticipantOrAdmin(User viewer, Transaction tx) {
        if (viewer.getRole() == UserRole.ADMIN) return true;
        return viewer.getId().equals(tx.getBuyer().getId())
                || viewer.getId().equals(tx.getSeller().getId());
    }
}