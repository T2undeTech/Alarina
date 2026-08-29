package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.controller.dto.DispatchRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Payment;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.PaymentPurpose;
import com.alarina.model.enums.PaymentStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.PaymentRepository;
import com.alarina.repository.PayoutRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.paystack.PaystackService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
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
 * Database-backed integration tests for the rest of the escrow happy path in
 * EscrowEngineService: dispatch (PAID -> DISPATCHED), confirm-receipt and
 * completion (DISPATCHED -> DELIVERED -> COMPLETED), including that completion
 * releases the escrow and creates a payout row.
 *
 * <p>Stage 2 of the escrow-lifecycle batch (stage 1 was funding, in
 * EscrowFundingTest). These transitions do NOT call Paystack directly —
 * completion only records a payout row; the real transfer is a separate
 * scheduled sweep. So no Paystack behaviour is stubbed here; PaystackService is
 * still replaced with a @MockitoBean only because the escrow engine depends on
 * it and the test context must supply the bean.
 *
 * <p>All tests use STANDARD_COURIER to avoid the Local Dispatch delivery-code
 * and mutual-consent machinery. Dispatch requires the seller to have paid the
 * platform fee (a confirmed SELLER_PLATFORM_FEE payment), so the dispatch-success
 * setup persists one; the completion tests use the legacy path (no platform
 * fee) and only need a HELD escrow record.
 *
 * <p>@SpringBootTest against H2 with @Transactional per-test rollback.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class EscrowDispatchCompletionTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");
    private static final String TRACKING = "TRACK1234567";

    @Autowired
    private EscrowEngineService escrowEngineService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private EscrowRecordRepository escrowRecordRepository;

    @Autowired
    private PayoutRepository payoutRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;

    @BeforeEach
    void setUp() {
        buyer = persistUser("dispatch-buyer@example.com", "Dispatch Buyer", UserRole.BUYER);
        seller = persistUser("dispatch-seller@example.com", "Dispatch Seller", UserRole.SELLER);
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

    /** A transaction (STANDARD_COURIER) in the given state. */
    private Transaction persistTransaction(TransactionStatus status) {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for dispatch/completion testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
        tx.setStatus(status);
        return transactionRepository.save(tx);
    }

    /** A HELD escrow record for the transaction (completeInternal needs it). */
    private EscrowRecord persistHeldEscrow(Transaction tx) {
        EscrowRecord e = new EscrowRecord();
        e.setTransaction(tx);
        e.setHeldAmount(tx.getAgreedAmount());
        e.setStatus(EscrowStatus.HELD);
        return escrowRecordRepository.save(e);
    }

    /** A SUCCESSFUL SELLER_PLATFORM_FEE payment — satisfies the dispatch fee gate. */
    private Payment persistConfirmedPlatformFee(Transaction tx) {
        Payment p = new Payment();
        p.setTransaction(tx);
        p.setGatewayReference("ALARINA-FEE-" + tx.getId());
        p.setAmount(new BigDecimal("200.00"));
        p.setStatus(PaymentStatus.SUCCESSFUL);
        p.setPurpose(PaymentPurpose.SELLER_PLATFORM_FEE);
        return paymentRepository.save(p);
    }

    private static DispatchRequest emptyDispatchDetails() {
        return new DispatchRequest(null, null, null, null);
    }

    // ── Dispatch: PAID -> DISPATCHED ────────────────────────────────────

    @Test
    @DisplayName("Dispatch from PAID, with the platform fee paid and a tracking number, moves to DISPATCHED")
    void dispatch_fromPaid_withFeePaid_succeeds() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(tx);

        Transaction result = escrowEngineService.confirmDispatch(
                tx.getId(), seller, emptyDispatchDetails(), TRACKING, "GIG Logistics");

        assertEquals(TransactionStatus.DISPATCHED, result.getStatus(),
                "a PAID transaction with the fee paid and a tracking number must become DISPATCHED");
    }

    @Test
    @DisplayName("Dispatch from a non-PAID state is refused (state guard precedes the fee gate)")
    void dispatch_fromAccepted_throwsInvalidState() {
        // No fee setup: the state check runs before the fee gate, so this proves
        // the state guard on its own.
        Transaction tx = persistTransaction(TransactionStatus.ACCEPTED);
        assertThrows(InvalidStateException.class,
                () -> escrowEngineService.confirmDispatch(
                        tx.getId(), seller, emptyDispatchDetails(), TRACKING, "GIG"),
                "a transaction can only be dispatched from PAID");
    }

    @Test
    @DisplayName("Dispatch without the platform fee paid is refused")
    void dispatch_withoutPlatformFee_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        // No platform-fee payment persisted.
        assertThrows(InvalidStateException.class,
                () -> escrowEngineService.confirmDispatch(
                        tx.getId(), seller, emptyDispatchDetails(), TRACKING, "GIG"),
                "the seller must have paid the platform fee before dispatching");
    }

    @Test
    @DisplayName("Dispatch of a Standard Courier shipment with no tracking number is refused")
    void dispatch_standardCourier_noTracking_throwsValidation() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(tx);
        assertThrows(EntityValidationException.class,
                () -> escrowEngineService.confirmDispatch(
                        tx.getId(), seller, emptyDispatchDetails(), null, "GIG"),
                "a tracking number is required to dispatch a Standard Courier shipment");
    }

    @Test
    @DisplayName("A buyer cannot dispatch (only the seller can)")
    void dispatch_byBuyer_throwsAccessDenied() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(tx);
        assertThrows(AccessDeniedException.class,
                () -> escrowEngineService.confirmDispatch(
                        tx.getId(), buyer, emptyDispatchDetails(), TRACKING, "GIG"),
                "only the seller may dispatch");
    }

    // ── Dispatch: tracking-number uniqueness + format ───────────────────

    @Test
    @DisplayName("Dispatch stores the tracking number normalised to uppercase")
    void dispatch_trackingNumber_storedUppercase() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(tx);

        // Lowercase input; the gate runs on the normalised (uppercased) value,
        // so this passes and is stored uppercase.
        Transaction result = escrowEngineService.confirmDispatch(
                tx.getId(), seller, emptyDispatchDetails(), "track1234567", "GIG Logistics");

        assertEquals("TRACK1234567", result.getTrackingNumber(),
                "the tracking number must be stored trimmed and uppercased");
    }

    @Test
    @DisplayName("Dispatch with a tracking number already used on another transaction is refused")
    void dispatch_duplicateTrackingNumber_rejected() {
        // Transaction A takes the number.
        Transaction a = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(a);
        escrowEngineService.confirmDispatch(
                a.getId(), seller, emptyDispatchDetails(), TRACKING, "GIG");

        // Transaction B tries to reuse it.
        Transaction b = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(b);
        EntityValidationException ex = assertThrows(EntityValidationException.class,
                () -> escrowEngineService.confirmDispatch(
                        b.getId(), seller, emptyDispatchDetails(), TRACKING, "GIG"),
                "a tracking number already linked to another transaction must be refused");
        assertEquals("This tracking number is already linked to another transaction.",
                ex.getMessage(),
                "the seller must be told the number is already in use");
    }

    @Test
    @DisplayName("Dispatch with the same number in a different case is still a duplicate (case-insensitive)")
    void dispatch_duplicateTrackingNumber_caseInsensitive() {
        Transaction a = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(a);
        escrowEngineService.confirmDispatch(
                a.getId(), seller, emptyDispatchDetails(), "TRACK1234567", "GIG");

        // Lowercase spelling of the same number → normalises to the same value.
        Transaction b = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(b);
        assertThrows(EntityValidationException.class,
                () -> escrowEngineService.confirmDispatch(
                        b.getId(), seller, emptyDispatchDetails(), "track1234567", "GIG"),
                "the same number in a different case is the same number");
    }

    @Test
    @DisplayName("Dispatch tracking-number format gate: 9 chars rejected, 10 accepted")
    void dispatch_trackingFormat_lowerBoundary() {
        // 9 characters — one under the minimum → rejected.
        Transaction shortTx = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(shortTx);
        assertThrows(EntityValidationException.class,
                () -> escrowEngineService.confirmDispatch(
                        shortTx.getId(), seller, emptyDispatchDetails(), "TRACK1234", "GIG"),
                "9 characters is below the 10-character minimum");

        // 10 characters — exactly the minimum → accepted.
        Transaction okTx = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(okTx);
        Transaction result = escrowEngineService.confirmDispatch(
                okTx.getId(), seller, emptyDispatchDetails(), "TRACK12345", "GIG");
        assertEquals(TransactionStatus.DISPATCHED, result.getStatus(),
                "10 characters is exactly the minimum and must be accepted");
    }

    @Test
    @DisplayName("Dispatch tracking-number format gate: 20 chars accepted, 21 rejected")
    void dispatch_trackingFormat_upperBoundary() {
        // 20 characters — exactly the maximum → accepted.
        Transaction okTx = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(okTx);
        Transaction result = escrowEngineService.confirmDispatch(
                okTx.getId(), seller, emptyDispatchDetails(), "ABCDEFGHIJ1234567890", "GIG");
        assertEquals(TransactionStatus.DISPATCHED, result.getStatus(),
                "20 characters is exactly the maximum and must be accepted");

        // 21 characters — one over → rejected.
        Transaction longTx = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(longTx);
        assertThrows(EntityValidationException.class,
                () -> escrowEngineService.confirmDispatch(
                        longTx.getId(), seller, emptyDispatchDetails(), "ABCDEFGHIJ12345678901", "GIG"),
                "21 characters is above the 20-character maximum");
    }

    @Test
    @DisplayName("Dispatch with a non-alphanumeric tracking number is refused")
    void dispatch_nonAlphanumericTracking_rejected() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(tx);
        // Contains a hyphen → fails the letters/digits-only gate.
        assertThrows(EntityValidationException.class,
                () -> escrowEngineService.confirmDispatch(
                        tx.getId(), seller, emptyDispatchDetails(), "TRACK-123456", "GIG"),
                "a tracking number with a hyphen is not letters-or-digits only");
    }

    @Test
    @DisplayName("existsByTrackingNumberAndIdNot excludes the transaction itself")
    void trackingUniqueness_excludesSelf() {
        // A holds the number.
        Transaction a = persistTransaction(TransactionStatus.PAID);
        persistConfirmedPlatformFee(a);
        escrowEngineService.confirmDispatch(
                a.getId(), seller, emptyDispatchDetails(), TRACKING, "GIG");

        Transaction b = persistTransaction(TransactionStatus.PAID);

        // A does NOT clash with itself (self-excluded) ...
        assertFalse(
                transactionRepository.existsByTrackingNumberAndIdNot(TRACKING, a.getId()),
                "a transaction's own number must not count as a clash for itself");
        // ... but B WOULD clash with A.
        assertTrue(
                transactionRepository.existsByTrackingNumberAndIdNot(TRACKING, b.getId()),
                "another transaction with the same number is a clash");
    }

    // ── Confirm receipt: DISPATCHED -> DELIVERED -> COMPLETED ───────────

    @Test
    @DisplayName("Buyer confirms receipt of a dispatched item: transaction DELIVERED (inspecting), escrow still HELD, funds not released")
    void confirmReceipt_fromDispatched_entersInspectionHold() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);
        Transaction result = escrowEngineService.confirmReceipt(
                tx.getId(), buyer, null, "127.0.0.1");
        // Confirming receipt now opens the inspection window — it does NOT complete
        // the deal or release funds. The deal sits in DELIVERED (inspecting) until
        // the inspection-window expiry monitor completes it (or the buyer raises a
        // return). Money stays held; no payout is created yet.
        assertEquals(TransactionStatus.DELIVERED, result.getStatus(),
                "confirming receipt must move the transaction to DELIVERED (inspecting), not COMPLETED");
        assertNotNull(result.getDeliveredAt(),
                "confirming receipt must stamp the delivered/inspection-start time");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "the escrow must stay HELD during the inspection window — funds not released at confirm");
        assertTrue(payoutRepository.findByTransaction(tx).isEmpty(),
                "no payout may be created at confirm — the payout comes only when the deal completes");
    }

    @Test
    @DisplayName("Confirming receipt on a non-DISPATCHED transaction is refused")
    void confirmReceipt_fromPaid_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);
        persistHeldEscrow(tx);
        assertThrows(InvalidStateException.class,
                () -> escrowEngineService.confirmReceipt(tx.getId(), buyer, null, "127.0.0.1"),
                "receipt can only be confirmed from DISPATCHED");
    }

    @Test
    @DisplayName("A non-buyer cannot confirm receipt")
    void confirmReceipt_bySeller_throwsAccessDenied() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);
        assertThrows(AccessDeniedException.class,
                () -> escrowEngineService.confirmReceipt(tx.getId(), seller, null, "127.0.0.1"),
                "only the buyer may confirm receipt");
    }

    // ── Complete + auto-complete: DELIVERED -> COMPLETED ────────────────

    @Test
    @DisplayName("Completing a DELIVERED transaction moves it to COMPLETED and releases the escrow")
    void completeTransaction_fromDelivered_completes() {
        Transaction tx = persistTransaction(TransactionStatus.DELIVERED);
        persistHeldEscrow(tx);

        Transaction result = escrowEngineService.completeTransaction(tx.getId());

        assertEquals(TransactionStatus.COMPLETED, result.getStatus(),
                "a DELIVERED transaction must complete");
        assertEquals(EscrowStatus.RELEASED,
                escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow().getStatus(),
                "completing must release the escrow");
    }

    @Test
    @DisplayName("Completing a non-DELIVERED transaction is refused")
    void completeTransaction_fromDispatched_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);
        assertThrows(InvalidStateException.class,
                () -> escrowEngineService.completeTransaction(tx.getId()),
                "a transaction can only be completed from DELIVERED");
    }

    @Test
    @DisplayName("Auto-complete releases a dispatched transaction whose buyer never confirmed")
    void autoCompleteDispatched_fromDispatched_completes() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);

        Transaction result = escrowEngineService.autoCompleteDispatched(tx.getId());

        assertEquals(TransactionStatus.COMPLETED, result.getStatus(),
                "auto-complete must complete a dispatched transaction past its grace window");
        assertEquals(EscrowStatus.RELEASED,
                escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow().getStatus(),
                "auto-complete must release the escrow");
    }


}