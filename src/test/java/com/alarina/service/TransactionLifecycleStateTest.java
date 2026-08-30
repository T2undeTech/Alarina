package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.security.access.AccessDeniedException;

/**
 * Database-backed integration tests for the EARLY transaction lifecycle
 * state guards in TransactionService: accept, reject, cancel, and the Local
 * Dispatch consent step.
 *
 * <p>SCOPE: this covers only the transitions TransactionService itself owns —
 * INITIATED -> ACCEPTED / REJECTED / CANCELLED, and consent while pre-dispatch.
 * The later transitions (PAID, DISPATCHED, DELIVERED, COMPLETED, DISPUTED,
 * REFUNDED) live in other services (payment / escrow / dispatch / dispute) and
 * are a separate batch (4b). This is stated plainly so the coverage isn't
 * mistaken for the whole finite-state machine.
 *
 * <p>These are the first true database-backed tests: @SpringBootTest starts the
 * whole application against the in-memory H2 database (the 'test' profile),
 * proving the test foundation carries integration testing, not just pure unit
 * tests. @Transactional rolls each test back, so rows never leak between tests.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TransactionLifecycleStateTest {

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private UserRepository userRepository;

    private User buyer;
    private User seller;

    @BeforeEach
    void setUp() {
        buyer = persistUser("buyer.lifecycle@example.com", "Lifecycle Buyer", UserRole.BUYER);
        seller = persistUser("seller.lifecycle@example.com", "Lifecycle Seller", UserRole.SELLER);
    }

    /** A KYC-VERIFIED, enabled, un-moderated user — clean enough to pass every gate. */
    private User persistUser(String email, String fullName, UserRole role) {
        User user = new User();
        user.setEmail(email);
        user.setFullName(fullName);
        user.setPasswordHash("$2a$12$abcdefghijklmnopqrstuvABCDEFGHIJKLMNOPQRSTUVWXYZ0123");
        user.setRole(role);
        user.setKycStatus(KycStatus.VERIFIED);
        user.setEnabled(true);
        user.setPhoneNumber("+234800" + Math.abs(email.hashCode() % 10000000));
        // Sellers need a verified payout account (a Paystack recipient code) to
        // pass the accept-time payout gate; give fixture sellers one by default.
        if (role == UserRole.SELLER) {
            user.setPaystackRecipientCode("RCP_test_fixture");
        }
        return userRepository.save(user);
    }

    /** Build and persist a Transaction in an exact state and delivery mode. */
    private Transaction persist(TransactionStatus status, DeliveryMode mode) {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for lifecycle state testing.");
        BigDecimal amount = new BigDecimal("20000.00");
        tx.setAgreedAmount(amount);
        tx.setEscrowFee(amount.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(mode);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
        tx.setStatus(status);
        return transactionRepository.save(tx);
    }

    // ── Accept ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("Accept from INITIATED moves the transaction to ACCEPTED")
    void accept_fromInitiated_succeeds() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        Transaction result = transactionService.acceptTransaction(tx.getId(), seller);
        assertEquals(TransactionStatus.ACCEPTED, result.getStatus(),
                "an INITIATED transaction the seller accepts must become ACCEPTED");
    }

    @Test
    @DisplayName("Accept on an already-ACCEPTED transaction is rejected")
    void accept_fromAccepted_throwsInvalidState() {
        Transaction tx = persist(TransactionStatus.ACCEPTED, DeliveryMode.STANDARD_COURIER);
        assertThrows(InvalidStateException.class,
                () -> transactionService.acceptTransaction(tx.getId(), seller),
                "accepting a transaction that is already ACCEPTED must be refused");
    }

    @Test
    @DisplayName("Accept on a PAID transaction is rejected")
    void accept_fromPaid_throwsInvalidState() {
        Transaction tx = persist(TransactionStatus.PAID, DeliveryMode.STANDARD_COURIER);
        assertThrows(InvalidStateException.class,
                () -> transactionService.acceptTransaction(tx.getId(), seller),
                "accepting a transaction that is already PAID must be refused");
    }

    @Test
    @DisplayName("A buyer cannot accept a transaction (only the seller can)")
    void accept_byBuyer_throwsAccessDenied() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        assertThrows(AccessDeniedException.class,
                () -> transactionService.acceptTransaction(tx.getId(), buyer),
                "only the seller may accept; a buyer attempting it must be refused");
    }

    // ── Reject ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("Reject from INITIATED moves the transaction to REJECTED")
    void reject_fromInitiated_succeeds() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        Transaction result = transactionService.rejectTransaction(tx.getId(), seller, "Out of stock");
        assertEquals(TransactionStatus.REJECTED, result.getStatus(),
                "an INITIATED transaction the seller rejects must become REJECTED");
    }

    @Test
    @DisplayName("Reject on an ACCEPTED transaction is rejected")
    void reject_fromAccepted_throwsInvalidState() {
        Transaction tx = persist(TransactionStatus.ACCEPTED, DeliveryMode.STANDARD_COURIER);
        assertThrows(InvalidStateException.class,
                () -> transactionService.rejectTransaction(tx.getId(), seller, "too late"),
                "a transaction can only be rejected while INITIATED");
    }

    // ── Cancel ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("Buyer cancels an INITIATED transaction with no reason - allowed")
    void cancel_initiatedByBuyer_noReason_succeeds() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        Transaction result = transactionService.cancelTransaction(tx.getId(), buyer, null);
        assertEquals(TransactionStatus.CANCELLED, result.getStatus(),
                "a buyer may cancel an INITIATED transaction without giving a reason");
    }

    @Test
    @DisplayName("Cancelling an ACCEPTED transaction with a reason - allowed")
    void cancel_acceptedWithReason_succeeds() {
        Transaction tx = persist(TransactionStatus.ACCEPTED, DeliveryMode.STANDARD_COURIER);
        Transaction result = transactionService.cancelTransaction(tx.getId(), buyer, "Changed my mind");
        assertEquals(TransactionStatus.CANCELLED, result.getStatus(),
                "an ACCEPTED transaction can be cancelled when a reason is given");
    }

    @Test
    @DisplayName("Cancelling an ACCEPTED transaction with no reason is refused")
    void cancel_acceptedNoReason_throwsValidation() {
        Transaction tx = persist(TransactionStatus.ACCEPTED, DeliveryMode.STANDARD_COURIER);
        assertThrows(EntityValidationException.class,
                () -> transactionService.cancelTransaction(tx.getId(), buyer, null),
                "cancelling an ACCEPTED transaction requires a reason");
    }

    @Test
    @DisplayName("Cancelling a PAID transaction is refused (too late to cancel)")
    void cancel_fromPaid_throwsInvalidState() {
        Transaction tx = persist(TransactionStatus.PAID, DeliveryMode.STANDARD_COURIER);
        assertThrows(InvalidStateException.class,
                () -> transactionService.cancelTransaction(tx.getId(), buyer, "want out"),
                "a transaction can only be cancelled while INITIATED or ACCEPTED");
    }

    // ── Local Dispatch consent ──────────────────────────────────────────

    @Test
    @DisplayName("Buyer records Local Dispatch consent on an INITIATED transaction - allowed")
    void consent_localDispatchInitiated_buyer_succeeds() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.LOCAL_DISPATCH);
        Transaction result = transactionService.recordBuyerDispatchConsent(tx.getId(), buyer);
        assertTrue(result.isBuyerDispatchConsented(),
                "the buyer's Local Dispatch consent flag must be set");
    }

    @Test
    @DisplayName("Recording consent after dispatch is refused")
    void consent_afterDispatch_throwsInvalidState() {
        Transaction tx = persist(TransactionStatus.DISPATCHED, DeliveryMode.LOCAL_DISPATCH);
        assertThrows(InvalidStateException.class,
                () -> transactionService.recordBuyerDispatchConsent(tx.getId(), buyer),
                "consent can only be recorded before dispatch");
    }
}