package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.CancellationRequest;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Refund;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.CancellationDecision;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.CancellationRequestRepository;
import com.alarina.repository.DisputeRepository;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.RefundRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.paystack.PaystackService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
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
 * Database-backed integration tests for the mutual post-payment cancellation
 * flow (CancellationService) — the last money sub-batch.
 *
 * <p>A mutual cancellation is a clean, no-fault exit from a funded (PAID) deal,
 * distinct from a dispute. Either party requests it; the counterparty accepts
 * (the buyer is refunded in full and the deal is cancelled) or declines (the
 * requester's only remaining lever is a dispute); the requester may withdraw a
 * pending request before the counterparty acts. These tests drive that flow
 * through real calls and check the guards on each step.
 *
 * <p>The refund symmetry is the headline: the buyer paid the agreed amount plus
 * a 1% buyer fee (20,000 + 200 = 20,200.00) at funding, and on an accepted
 * cancellation the same 20,200.00 is refunded. Accepting records that refund as
 * a row (the real gateway reversal is a separate scheduled sweep), so no Paystack
 * behaviour is stubbed; PaystackService is a @MockitoBean only so the context can
 * supply the bean.
 *
 * <p>OUT OF SCOPE (deferred, recorded): RefundService's Paystack execution
 * machinery (the sweep, initiate, confirm, reconcile), the auto-decline monitor,
 * and pre-payment cancellation (already covered in the transaction-lifecycle
 * batch). @SpringBootTest against H2 with @Transactional rollback.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class CancellationFlowTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");
    private static final BigDecimal FULL_REFUND = new BigDecimal("20200.00");

    @Autowired
    private CancellationService cancellationService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private EscrowRecordRepository escrowRecordRepository;

    @Autowired
    private CancellationRequestRepository cancellationRequestRepository;

    @Autowired
    private DisputeRepository disputeRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;
    private User stranger;

    @BeforeEach
    void setUp() {
        buyer = persistUser("cancel-buyer@example.com", "Cancel Buyer", UserRole.BUYER);
        seller = persistUser("cancel-seller@example.com", "Cancel Seller", UserRole.SELLER);
        stranger = persistUser("cancel-stranger@example.com", "Cancel Stranger", UserRole.BUYER);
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
        tx.setItemDescription("An item used only for cancellation testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
        tx.setStatus(status);
        return transactionRepository.save(tx);
    }

    private EscrowRecord persistHeldEscrow(Transaction tx) {
        EscrowRecord e = new EscrowRecord();
        e.setTransaction(tx);
        e.setHeldAmount(tx.getAgreedAmount());
        e.setStatus(EscrowStatus.HELD);
        return escrowRecordRepository.save(e);
    }

    private Dispute persistActiveDispute(Transaction tx) {
        Dispute d = new Dispute();
        d.setTransaction(tx);
        d.setRaisedBy(buyer);
        d.setReason("Test dispute");
        d.setStatus(DisputeStatus.OPEN);
        d.setOutcome(DisputeOutcome.PENDING);
        return disputeRepository.save(d);
    }

    /** A settled (terminal) cancellation request by the given requester, used to
     *  trigger the one-request-per-requester guard. */
    private void persistSettledRequestBy(Transaction tx, User requester, CancellationDecision decision) {
        CancellationRequest cr = new CancellationRequest();
        cr.setTransaction(tx);
        cr.setRequester(requester);
        cr.setDecision(decision);
        cr.setDecidedAt(Instant.now());
        cancellationRequestRepository.save(cr);
    }

    // ── requestCancellation ─────────────────────────────────────────────

    @Test
    @DisplayName("A buyer requests cancellation on a funded deal: a PENDING request is created")
    void request_fromPaid_byBuyer_createsPendingRequest() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);

        CancellationRequest cr = cancellationService.requestCancellation(
                tx.getId(), buyer, "No longer need it");

        assertEquals(CancellationDecision.PENDING, cr.getDecision(),
                "a new cancellation request must be PENDING");
        assertEquals(buyer.getId(), cr.getRequester().getId(),
                "the request must record who raised it");
    }

    @Test
    @DisplayName("A cancellation request cannot be raised on a non-funded deal")
    void request_fromNonPaid_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.ACCEPTED);
        assertThrows(InvalidStateException.class,
                () -> cancellationService.requestCancellation(tx.getId(), buyer, "too early"),
                "a cancellation request can only be raised while PAID");
    }

    @Test
    @DisplayName("A stranger cannot request cancellation")
    void request_byStranger_throwsAccessDenied() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        assertThrows(AccessDeniedException.class,
                () -> cancellationService.requestCancellation(tx.getId(), stranger, "not mine"),
                "only a party to the transaction may request cancellation");
    }

    @Test
    @DisplayName("A cancellation request cannot be raised while a dispute is active")
    void request_withActiveDispute_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        persistActiveDispute(tx);
        assertThrows(InvalidStateException.class,
                () -> cancellationService.requestCancellation(tx.getId(), buyer, "want out"),
                "a cancellation cannot be requested while a dispute is active");
    }

    @Test
    @DisplayName("A second cancellation request cannot be raised while one is pending")
    void request_withPendingRequest_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        cancellationService.requestCancellation(tx.getId(), buyer, "first");   // now PENDING
        assertThrows(InvalidStateException.class,
                () -> cancellationService.requestCancellation(tx.getId(), seller, "second"),
                "only one pending cancellation request is allowed at a time");
    }

    @Test
    @DisplayName("A requester cannot make a second cancellation request after their first was settled")
    void request_sameRequesterAgain_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        // The buyer already made one that was declined (terminal).
        persistSettledRequestBy(tx, buyer, CancellationDecision.DECLINED);
        assertThrows(InvalidStateException.class,
                () -> cancellationService.requestCancellation(tx.getId(), buyer, "again"),
                "a requester may only make one cancellation request per transaction");
    }

    @Test
    @DisplayName("A cancellation request with no reason is refused")
    void request_blankReason_throwsValidation() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        assertThrows(EntityValidationException.class,
                () -> cancellationService.requestCancellation(tx.getId(), buyer, "  "),
                "a cancellation request must give a reason");
    }

    // ── acceptCancellation ──────────────────────────────────────────────

    @Test
    @DisplayName("The counterparty accepts a cancellation: escrow refunded, deal cancelled, request accepted, and the full 20,200.00 recorded as a refund")
    void accept_byCounterparty_refundsAndCancels() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        // Buyer requests; seller (the counterparty) accepts.
        cancellationService.requestCancellation(tx.getId(), buyer, "mutual exit");

        CancellationRequest accepted = cancellationService.acceptCancellation(tx.getId(), seller);

        assertEquals(CancellationDecision.ACCEPTED, accepted.getDecision(),
                "the accepted request must be ACCEPTED");
        assertEquals(EscrowStatus.REFUNDED,
                escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow().getStatus(),
                "accepting a cancellation must refund the escrow");
        assertEquals(TransactionStatus.CANCELLED,
                transactionRepository.findById(tx.getId()).orElseThrow().getStatus(),
                "accepting a cancellation must cancel the transaction");
        // The buyer is made whole for the full amount paid: agreed + 1% buyer fee.
        List<Refund> refunds = refundRepository.findByTransaction(tx);
        assertTrue(refunds.size() == 1 && refunds.get(0).getAmount().compareTo(FULL_REFUND) == 0,
                "accepting must record a single refund for the full 20,200.00 paid");
    }

    @Test
    @DisplayName("The requester cannot accept their own cancellation request")
    void accept_byRequester_throwsAccessDenied() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        cancellationService.requestCancellation(tx.getId(), buyer, "mine");   // buyer requested
        assertThrows(AccessDeniedException.class,
                () -> cancellationService.acceptCancellation(tx.getId(), buyer),
                "the requester cannot accept their own request (only the counterparty can)");
    }

    // ── declineCancellation ─────────────────────────────────────────────

    @Test
    @DisplayName("The counterparty declines a cancellation: request declined, deal stays PAID, escrow stays HELD")
    void decline_byCounterparty_declinesAndLeavesPaid() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        cancellationService.requestCancellation(tx.getId(), buyer, "please cancel");

        CancellationRequest declined = cancellationService.declineCancellation(
                tx.getId(), seller, "I've already shipped preparations");

        assertEquals(CancellationDecision.DECLINED, declined.getDecision(),
                "the declined request must be DECLINED");
        assertEquals(TransactionStatus.PAID,
                transactionRepository.findById(tx.getId()).orElseThrow().getStatus(),
                "declining leaves the transaction PAID");
        assertEquals(EscrowStatus.HELD,
                escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow().getStatus(),
                "declining leaves the escrow HELD");
    }

    @Test
    @DisplayName("Declining a cancellation with no reason is refused")
    void decline_blankReason_throwsValidation() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        cancellationService.requestCancellation(tx.getId(), buyer, "please cancel");
        assertThrows(EntityValidationException.class,
                () -> cancellationService.declineCancellation(tx.getId(), seller, "  "),
                "declining a cancellation must give a reason");
    }

    // ── withdrawCancellation ────────────────────────────────────────────

    @Test
    @DisplayName("The requester withdraws their own pending cancellation: request withdrawn, deal stays PAID")
    void withdraw_byRequester_withdrawsAndLeavesPaid() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        cancellationService.requestCancellation(tx.getId(), buyer, "changed my mind maybe");

        CancellationRequest withdrawn = cancellationService.withdrawCancellation(tx.getId(), buyer);

        assertEquals(CancellationDecision.WITHDRAWN, withdrawn.getDecision(),
                "the withdrawn request must be WITHDRAWN");
        assertEquals(TransactionStatus.PAID,
                transactionRepository.findById(tx.getId()).orElseThrow().getStatus(),
                "withdrawing leaves the transaction PAID");
    }

    @Test
    @DisplayName("The counterparty cannot withdraw the requester's cancellation")
    void withdraw_byCounterparty_throwsAccessDenied() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        cancellationService.requestCancellation(tx.getId(), buyer, "my request");   // buyer requested
        assertThrows(AccessDeniedException.class,
                () -> cancellationService.withdrawCancellation(tx.getId(), seller),
                "only the requester may withdraw their own request");
    }
}