package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.alarina.exception.PermanentPaymentException;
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
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.paystack.PaystackService;
import com.alarina.service.paystack.PaystackVerifyResponse;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-backed integration tests for escrow FUNDING — the ACCEPTED -> PAID
 * transition in EscrowEngineService.confirmPayment(reference).
 *
 * <p>FIRST USE OF A MOCK IN THIS PROJECT. confirmPayment verifies the charge
 * with Paystack (the outside payment gateway) before funding. A test must never
 * call the real gateway, so PaystackService is replaced with a Mockito mock via
 * @MockitoBean, and each test tells the mock what to return (a successful or
 * failed verification, with a given amount). Everything else is real: the app
 * runs against the in-memory H2 database, and the test creates real Payment,
 * Transaction, and User records and checks the real EscrowRecord afterwards.
 *
 * <p>SCOPE (stage 1 of the escrow-lifecycle batch): the core funding behaviours
 * — a verified charge funds the escrow, and each guard (failed charge, wrong
 * amount, duplicate delivery, unknown reference) correctly refuses to fund. Two
 * further branches of confirmPayment are OUT OF SCOPE for this stage and noted
 * for a later stage: the "charged-but-not-fundable" auto-refund path (a charge
 * landing on a no-longer-ACCEPTED transaction), and SELLER_PLATFORM_FEE routing.
 *
 * <p>@Transactional rolls each test back. @MockitoBean replaces the real
 * PaystackService bean in the running context (not @MockBean — deprecated on
 * Spring Boot 3.5).
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class EscrowFundingTest {

    private static final String REF = "ALARINA-TEST-REF-0001";
    private static final BigDecimal AGREED = new BigDecimal("20000.00");
    // Buyer total = agreed + buyer fee (1% of agreed = 200.00) = 20,200.00.
    private static final BigDecimal BUYER_TOTAL = new BigDecimal("20200.00");

    @Autowired
    private EscrowEngineService escrowEngineService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private PaymentRepository paymentRepository;

    @Autowired
    private EscrowRecordRepository escrowRecordRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;

    @BeforeEach
    void setUp() {
        buyer = persistUser("escrow-buyer@example.com", "Escrow Buyer", UserRole.BUYER);
        seller = persistUser("escrow-seller@example.com", "Escrow Seller", UserRole.SELLER);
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

    /** An ACCEPTED transaction — the state confirmPayment funds from. */
    private Transaction persistAcceptedTransaction() {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for escrow funding testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
        tx.setStatus(TransactionStatus.ACCEPTED);
        return transactionRepository.save(tx);
    }

    /** A PENDING funding Payment for the transaction, amount = buyer total. */
    private Payment persistPendingPayment(Transaction tx, String reference, BigDecimal amount) {
        Payment p = new Payment();
        p.setTransaction(tx);
        p.setGatewayReference(reference);
        p.setAmount(amount);
        p.setStatus(PaymentStatus.PENDING);
        p.setPurpose(PaymentPurpose.FUNDING);
        return paymentRepository.save(p);
    }

    // ── 1. Verified success funds the escrow ────────────────────────────

    @Test
    @DisplayName("A verified successful charge funds the escrow: transaction PAID, escrow HELD, payment SUCCESSFUL")
    void confirmPayment_verifiedSuccess_fundsEscrow() {
        Transaction tx = persistAcceptedTransaction();
        persistPendingPayment(tx, REF, BUYER_TOTAL);
        when(paystackService.verifyPayment(REF)).thenReturn(
                new PaystackVerifyResponse("SUCCESSFUL", REF, BUYER_TOTAL, Instant.now(), "card"));

        escrowEngineService.confirmPayment(REF);

        Transaction funded = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.PAID, funded.getStatus(),
                "a verified successful charge must move the transaction to PAID");

        Optional<EscrowRecord> escrow = escrowRecordRepository.findByTransactionId(tx.getId());
        assertTrue(escrow.isPresent(), "an escrow record must be created when funding succeeds");
        assertEquals(EscrowStatus.HELD, escrow.get().getStatus(),
                "the escrow must be HELD after funding");
        assertEquals(0, AGREED.compareTo(escrow.get().getHeldAmount()),
                "the escrow holds the agreed amount (not the buyer total)");

        Payment saved = paymentRepository.findByGatewayReferenceForUpdate(REF).orElseThrow();
        assertEquals(PaymentStatus.SUCCESSFUL, saved.getStatus(),
                "the payment must be marked SUCCESSFUL after a verified charge");
    }

    // ── 2. A failed verification does not fund ──────────────────────────

    @Test
    @DisplayName("A charge that verifies as FAILED does not fund: payment FAILED, transaction stays ACCEPTED, no escrow")
    void confirmPayment_verifiedFailed_doesNotFund() {
        Transaction tx = persistAcceptedTransaction();
        persistPendingPayment(tx, REF, BUYER_TOTAL);
        when(paystackService.verifyPayment(REF)).thenReturn(
                new PaystackVerifyResponse("FAILED", REF, BUYER_TOTAL, Instant.now(), "card"));

        escrowEngineService.confirmPayment(REF);

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.ACCEPTED, after.getStatus(),
                "a failed charge must leave the transaction ACCEPTED");
        assertEquals(PaymentStatus.FAILED,
                paymentRepository.findByGatewayReferenceForUpdate(REF).orElseThrow().getStatus(),
                "a failed charge must mark the payment FAILED");
        assertTrue(escrowRecordRepository.findByTransactionId(tx.getId()).isEmpty(),
                "no escrow record may be created for a failed charge");
    }

    // ── 3. An amount mismatch does not fund ─────────────────────────────

    @Test
    @DisplayName("A verified charge for the wrong amount does not fund: payment stays PENDING, no escrow")
    void confirmPayment_amountMismatch_doesNotFund() {
        Transaction tx = persistAcceptedTransaction();
        persistPendingPayment(tx, REF, BUYER_TOTAL);
        // Verified SUCCESSFUL, but the amount does not match the buyer total.
        when(paystackService.verifyPayment(REF)).thenReturn(
                new PaystackVerifyResponse("SUCCESSFUL", REF, new BigDecimal("19999.00"),
                        Instant.now(), "card"));

        escrowEngineService.confirmPayment(REF);

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.ACCEPTED, after.getStatus(),
                "a wrong-amount charge must not fund; the transaction stays ACCEPTED");
        assertEquals(PaymentStatus.PENDING,
                paymentRepository.findByGatewayReferenceForUpdate(REF).orElseThrow().getStatus(),
                "a wrong-amount charge leaves the payment PENDING for reconciliation");
        assertTrue(escrowRecordRepository.findByTransactionId(tx.getId()).isEmpty(),
                "no escrow record may be created for a wrong-amount charge");
    }

    // ── 4. A duplicate on an already-SUCCESSFUL payment is a no-op ───────

    @Test
    @DisplayName("Confirming an already-SUCCESSFUL payment is a no-op (duplicate delivery is safe)")
    void confirmPayment_alreadySuccessful_isNoOp() {
        Transaction tx = persistAcceptedTransaction();
        Payment p = persistPendingPayment(tx, REF, BUYER_TOTAL);
        // Pre-set the payment to SUCCESSFUL to simulate a first delivery already handled.
        p.setStatus(PaymentStatus.SUCCESSFUL);
        paymentRepository.save(p);

        escrowEngineService.confirmPayment(REF);

        // No-op: the transaction is untouched (still ACCEPTED, since this test never
        // ran the funding path), and no escrow was created by this second call.
        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.ACCEPTED, after.getStatus(),
                "a duplicate confirm on an already-SUCCESSFUL payment must change nothing");
        assertTrue(escrowRecordRepository.findByTransactionId(tx.getId()).isEmpty(),
                "a duplicate confirm must not create a second escrow record");
    }

    // ── 5. An unknown reference is a permanent error ────────────────────

    @Test
    @DisplayName("Confirming an unknown gateway reference throws a permanent payment error")
    void confirmPayment_unknownReference_throwsPermanent() {
        // No payment persisted for this reference.
        assertThrows(PermanentPaymentException.class,
                () -> escrowEngineService.confirmPayment("ALARINA-DOES-NOT-EXIST"),
                "a reference with no matching payment can never be funded — permanent error");
    }
}