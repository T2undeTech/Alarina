package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.CancellationRequest;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.CancellationDecision;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeReasonType;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.ReturnStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.CancellationRequestRepository;
import com.alarina.repository.DisputeRepository;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.RefundRepository;
import com.alarina.repository.ReturnRequestRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.paystack.PaystackService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-backed integration tests for resolving a dispute
 * (DisputeService.resolve) and the two cross-entity guards on raising a
 * dispute — stage 2 of the dispute batch.
 *
 * <p>Covers the two clean resolution outcomes and the resolve guards:
 * FAVOUR_SELLER releases the escrow and completes the transaction;
 * FAVOUR_BUYER (refund now) refunds the escrow, reverses the transaction, and
 * records a refund row. Guards checked: only an admin may resolve; an outcome
 * is required; a partial refund needs an amount; and a dispute can only be
 * resolved once it is under review. Plus two raise guards from createDispute
 * that need other entities present: a transaction with an in-flight mandated
 * return, or a pending cancellation request, cannot be disputed.
 *
 * <p>None of these paths call Paystack: FAVOUR_BUYER records a refund row (the
 * real gateway refund is a separate scheduled sweep), so no gateway behaviour
 * is stubbed. PaystackService is a @MockitoBean only so the context supplies it.
 *
 * <p>OUT OF SCOPE (named in the batch record): the PARTIAL_REFUND execution
 * path, the re-judgment / bad-return round, the defer/resume/close/nudge admin
 * workflow, and the return-escalation dispute entry (that is the return
 * service's territory).
 *
 * <p>Setup: disputes are persisted directly as UNDER_REVIEW with an outcome of
 * PENDING and a response deadline already in the past, so the response-window
 * gate does not block resolution.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DisputeResolutionTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");

    @Autowired
    private DisputeService disputeService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private DisputeRepository disputeRepository;

    @Autowired
    private EscrowRecordRepository escrowRecordRepository;

    @Autowired
    private ReturnRequestRepository returnRequestRepository;

    @Autowired
    private CancellationRequestRepository cancellationRequestRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;
    private User admin;

    @BeforeEach
    void setUp() {
        buyer = persistUser("resolve-buyer@example.com", "Resolve Buyer", UserRole.BUYER);
        seller = persistUser("resolve-seller@example.com", "Resolve Seller", UserRole.SELLER);
        admin = persistUser("resolve-admin@example.com", "Resolve Admin", UserRole.ADMIN);
    }

    private User persistUser(String email, String fullName, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName(fullName);
        u.setPasswordHash("$2a$12$abcdefghijklmnopqrstuvABCDEFGHIJKLMNOPQRSTUVWXYZ0123");
        u.setRole(role);
        u.setKycStatus(KycStatus.VERIFIED);
        u.setEnabled(true);
        u.setPhoneNumber("+234800" + Math.abs(email.hashCode() % 10000000));
        return userRepository.save(u);
    }

    private Transaction persistTransaction(TransactionStatus status) {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for dispute-resolution testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
        tx.setStatus(status);
        return transactionRepository.save(tx);
    }

    /** A dispute in the given status, raised by the buyer, with the response
     *  window already elapsed and an initial (unresolved) outcome of PENDING. */
    private Dispute persistDispute(Transaction tx, DisputeStatus status) {
        Dispute d = new Dispute();
        d.setTransaction(tx);
        d.setRaisedBy(buyer);
        d.setReason("Test dispute reason");
        d.setReasonType(DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED);
        d.setStatus(status);
        d.setOutcome(DisputeOutcome.PENDING);
        // Response window already in the past, so resolution is not gated on it.
        d.setResponseDeadline(Instant.now().minus(1, ChronoUnit.DAYS));
        return disputeRepository.save(d);
    }

    private EscrowRecord persistHeldEscrow(Transaction tx) {
        EscrowRecord e = new EscrowRecord();
        e.setTransaction(tx);
        e.setHeldAmount(tx.getAgreedAmount());
        e.setStatus(EscrowStatus.HELD);
        return escrowRecordRepository.save(e);
    }

    // ── Resolution outcomes ─────────────────────────────────────────────

    @Test
    @DisplayName("Resolving in the seller's favour releases the escrow and completes the transaction")
    void resolve_favourSeller_releasesEscrowAndCompletes() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);
        Dispute d = persistDispute(tx, DisputeStatus.UNDER_REVIEW);

        disputeService.resolve(d.getId(), admin, DisputeOutcome.FAVOUR_SELLER,
                null, "Funds released to seller", null, null, false);

        assertEquals(EscrowStatus.RELEASED,
                escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow().getStatus(),
                "favouring the seller must release the escrow");
        assertEquals(TransactionStatus.COMPLETED,
                transactionRepository.findById(tx.getId()).orElseThrow().getStatus(),
                "favouring the seller must complete the transaction");
    }

    @Test
    @DisplayName("Resolving in the buyer's favour (refund now) refunds the escrow, reverses the transaction, and records a refund")
    void resolve_favourBuyerRefundNow_refundsAndReverses() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);
        Dispute d = persistDispute(tx, DisputeStatus.UNDER_REVIEW);

        disputeService.resolve(d.getId(), admin, DisputeOutcome.FAVOUR_BUYER,
                "Full refund to buyer", null, null, null, false);

        assertEquals(EscrowStatus.REFUNDED,
                escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow().getStatus(),
                "favouring the buyer (refund now) must refund the escrow");
        assertEquals(TransactionStatus.REFUNDED,
                transactionRepository.findById(tx.getId()).orElseThrow().getStatus(),
                "favouring the buyer (refund now) must reverse the transaction");
        // A refund row is recorded. Because the test transaction has no funding
        // payment, it lands NEEDS_MANUAL (the sentinel branch) rather than PENDING,
        // but a row is created either way — proving resolve recorded the refund.
        assertFalse(refundRepository.findByTransaction(tx).isEmpty(),
                "favouring the buyer (refund now) must record a refund row");
    }

    // ── Resolution guards ───────────────────────────────────────────────

    @Test
    @DisplayName("A non-admin cannot resolve a dispute")
    void resolve_byNonAdmin_throwsAccessDenied() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);
        Dispute d = persistDispute(tx, DisputeStatus.UNDER_REVIEW);

        assertThrows(AccessDeniedException.class,
                () -> disputeService.resolve(d.getId(), buyer, DisputeOutcome.FAVOUR_SELLER,
                        null, "note", null, null, false),
                "only an admin may resolve a dispute");
    }

    @Test
    @DisplayName("Resolving with no real outcome (PENDING) is refused")
    void resolve_withPendingOutcome_throwsValidation() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);
        Dispute d = persistDispute(tx, DisputeStatus.UNDER_REVIEW);

        assertThrows(EntityValidationException.class,
                () -> disputeService.resolve(d.getId(), admin, DisputeOutcome.PENDING,
                        null, null, null, null, false),
                "a resolution must choose a real outcome, not PENDING");
    }

    @Test
    @DisplayName("A partial-refund outcome with no amount is refused")
    void resolve_partialRefundWithoutAmount_throwsValidation() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);
        Dispute d = persistDispute(tx, DisputeStatus.UNDER_REVIEW);

        assertThrows(EntityValidationException.class,
                () -> disputeService.resolve(d.getId(), admin, DisputeOutcome.PARTIAL_REFUND,
                        null, null, null, null, false),
                "a partial refund requires an amount");
    }

    @Test
    @DisplayName("A dispute that is not yet under review cannot be resolved")
    void resolve_fromNonUnderReview_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);
        // OPEN, not UNDER_REVIEW.
        Dispute d = persistDispute(tx, DisputeStatus.OPEN);

        assertThrows(InvalidStateException.class,
                () -> disputeService.resolve(d.getId(), admin, DisputeOutcome.FAVOUR_SELLER,
                        null, "note", null, null, false),
                "a dispute can only be resolved once it is under review");
    }

    // ── Cross-entity raise guards (createDispute) ───────────────────────

    @Test
    @DisplayName("A transaction with an in-flight mandated return cannot be disputed")
    void createDispute_withOpenMandatedReturn_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.DELIVERED);
        // A prior dispute, and a mandated return (linked to it) still in flight.
        Dispute prior = persistDispute(tx, DisputeStatus.RESOLVED);
        ReturnRequest mandated = new ReturnRequest();
        mandated.setTransaction(tx);
        mandated.setDispute(prior);
        mandated.setReason("Mandated return from a resolved dispute");
        mandated.setStatus(ReturnStatus.REQUESTED);
        returnRequestRepository.save(mandated);

        assertThrows(InvalidStateException.class,
                () -> disputeService.createDispute(
                        tx.getId(), buyer, "dispute again", DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED),
                "a transaction with an in-flight mandated return cannot be disputed again");
    }

    @Test
    @DisplayName("A transaction with a pending cancellation request cannot be disputed")
    void createDispute_withPendingCancellation_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        CancellationRequest cr = new CancellationRequest();
        cr.setTransaction(tx);
        cr.setRequester(buyer);
        cr.setDecision(CancellationDecision.PENDING);
        cancellationRequestRepository.save(cr);

        assertThrows(InvalidStateException.class,
                () -> disputeService.createDispute(
                        tx.getId(), buyer, "dispute with pending cancel",
                        DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED),
                "a transaction with a pending cancellation cannot be disputed");
    }
}