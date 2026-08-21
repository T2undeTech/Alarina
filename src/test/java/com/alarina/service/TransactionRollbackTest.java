package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import com.alarina.service.paystack.PaystackVerifyResponse;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.NotificationRepository;
import com.alarina.repository.PaymentRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.paystack.PaystackService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Database rollback tests — proving a multi-step money operation is
 * all-or-nothing: if it fails partway through, everything it did so far is
 * undone, and no half-written state persists.
 *
 * <p>The operation under test is confirmPayment (escrow funding). On success it
 * makes three writes: it marks the Payment SUCCESSFUL, creates the EscrowRecord,
 * then advances the Transaction to PAID. The escrow record has a one-per-
 * transaction database constraint, which gives a realistic mid-operation
 * failure: if the transaction ALREADY has an escrow record, the create step
 * violates that constraint and the whole operation is rolled back. Because the
 * Payment write happened first, a correct rollback must undo it too — so the
 * test asserts the Payment is still PENDING afterwards. That is the proof of
 * atomicity: an earlier write, undone because a later step failed.
 *
 * <p>A positive-control test runs the same funding with no pre-existing escrow,
 * confirming all three writes commit together on success — the necessary
 * contrast to the rollback case.
 *
 * <p>NOTE: like the web-layer tests, this is NOT @Transactional. To observe the
 * service's OWN rollback, the setup must be committed to the database and then
 * re-read after the call; a test-owned transaction would hide the service's
 * rollback. Rows are cleaned up in @AfterEach. Paystack is mocked to verify the
 * charge as successful so the funding path proceeds to its writes.
 */
@SpringBootTest
@ActiveProfiles("test")
class TransactionRollbackTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");
    private static final BigDecimal BUYER_TOTAL = new BigDecimal("20200.00");
    private static final String REF = "ALARINA-ROLLBACK-TEST-REF";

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

    @Autowired
    private NotificationRepository notificationRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;
    private Transaction tx;
    private Payment payment;

    @BeforeEach
    void setUp() {
        buyer = persistUser("rollback-buyer@example.com", "Rollback Buyer", UserRole.BUYER);
        seller = persistUser("rollback-seller@example.com", "Rollback Seller", UserRole.SELLER);
        tx = persistAcceptedTransaction();
        payment = persistPendingFundingPayment(tx);

        // Paystack verifies the charge as a successful payment of the buyer total,
        // so confirmPayment proceeds to its funding writes.
        Mockito.when(paystackService.verifyPayment(REF)).thenReturn(
                new PaystackVerifyResponse("SUCCESSFUL", REF, BUYER_TOTAL, Instant.now(), "card"));
    }

    @AfterEach
    void tearDown() {
        // Child rows first, then parents (FK order). The funding path writes
        // notifications that reference the users, so those must go before the
        // user deletes. Cleanup must be complete: setUp re-inserts the SAME
        // emails for the next test, so leftover users would violate the unique
        // email constraint on the second test's setup.
        notificationRepository.deleteAll(notificationRepository.findByRecipient(buyer));
        notificationRepository.deleteAll(notificationRepository.findByRecipient(seller));
        escrowRecordRepository.findByTransactionId(tx.getId()).ifPresent(escrowRecordRepository::delete);
        paymentRepository.findById(payment.getId()).ifPresent(paymentRepository::delete);
        transactionRepository.deleteById(tx.getId());
        userRepository.delete(buyer);
        userRepository.delete(seller);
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

    private Transaction persistAcceptedTransaction() {
        Transaction t = new Transaction();
        t.setBuyer(buyer);
        t.setSeller(seller);
        t.setItemTitle("Test item");
        t.setItemDescription("An item used only for rollback testing.");
        t.setAgreedAmount(AGREED);
        t.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        t.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        t.setBuyerDispatchConsented(false);
        t.setSellerDispatchConsented(false);
        t.setDeliveryDeadline(LocalDate.now().plusDays(7));
        t.setStatus(TransactionStatus.ACCEPTED);
        return transactionRepository.save(t);
    }

    private Payment persistPendingFundingPayment(Transaction t) {
        Payment p = new Payment();
        p.setTransaction(t);
        p.setGatewayReference(REF);
        p.setAmount(BUYER_TOTAL);
        p.setStatus(PaymentStatus.PENDING);
        p.setPurpose(PaymentPurpose.FUNDING);
        return paymentRepository.save(p);
    }

    private EscrowRecord persistHeldEscrow(Transaction t) {
        EscrowRecord e = new EscrowRecord();
        e.setTransaction(t);
        e.setHeldAmount(t.getAgreedAmount());
        e.setStatus(EscrowStatus.HELD);
        return escrowRecordRepository.save(e);
    }

    // ── Rollback: a failed funding leaves no partial state ──────────────

    @Test
    @DisplayName("When funding fails partway (the escrow record can't be created), the whole operation rolls back: the payment stays PENDING, the transaction stays ACCEPTED, and no partial escrow is left")
    void confirmPayment_failsMidway_rollsBackFully() {
        // Pre-existing escrow record: the funding step that creates a new one will
        // violate the one-per-transaction constraint and fail.
        persistHeldEscrow(tx);

        // confirmPayment marks the payment SUCCESSFUL (first write), then tries to
        // create a second escrow record (second write) — which throws. The whole
        // operation must roll back.
        assertThrows(Exception.class,
                () -> escrowEngineService.confirmPayment(REF),
                "creating a second escrow record must fail on the one-per-transaction constraint");

        // The proof of atomicity: the payment's SUCCESSFUL write was undone.
        Payment after = paymentRepository.findById(payment.getId()).orElseThrow();
        assertEquals(PaymentStatus.PENDING, after.getStatus(),
                "the payment's status write must be rolled back — still PENDING, not SUCCESSFUL");
        // The transaction never advanced.
        Transaction txAfter = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.ACCEPTED, txAfter.getStatus(),
                "the transaction must not have advanced to PAID");
        // Still exactly the one pre-existing escrow record, unchanged — no partial
        // second one (the unique constraint guarantees at most one row).
        EscrowRecord escrowAfter = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrowAfter.getStatus(),
                "the pre-existing escrow record must be unchanged (still HELD)");
        assertEquals(0, escrowAfter.getHeldAmount().compareTo(AGREED),
                "the pre-existing escrow record's amount must be unchanged");
    }

    // ── Positive control: a successful funding commits every write ──────

    @Test
    @DisplayName("When funding succeeds, all three writes commit together: the payment is SUCCESSFUL, an escrow record is HELD, and the transaction is PAID")
    void confirmPayment_succeeds_commitsAllWrites() {
        // No pre-existing escrow — funding proceeds cleanly.
        escrowEngineService.confirmPayment(REF);

        Payment after = paymentRepository.findById(payment.getId()).orElseThrow();
        assertEquals(PaymentStatus.SUCCESSFUL, after.getStatus(),
                "a successful funding marks the payment SUCCESSFUL");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "a successful funding creates a HELD escrow record");
        assertTrue(escrow.getHeldAmount().compareTo(AGREED) == 0,
                "the escrow holds the agreed amount");
        Transaction txAfter = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.PAID, txAfter.getStatus(),
                "a successful funding advances the transaction to PAID");
    }
}