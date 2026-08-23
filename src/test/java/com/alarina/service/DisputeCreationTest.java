package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.DisputeReasonType;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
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
import com.alarina.service.paystack.PaystackService;

/**
 * Database-backed integration tests for raising a dispute
 * (DisputeService.createDispute) — stage 1 of the dispute batch.
 *
 * <p>Raising a dispute is a self-contained check: it reads the transaction and
 * a few repositories, applies the guards (who may raise, from what states, and
 * the mutual-exclusion rules), and creates a Dispute row. It does NOT change the
 * transaction's status — the dispute is tracked as its own entity while the
 * transaction keeps its PAID/DISPATCHED/DELIVERED state. So these tests assert a
 * Dispute is (or is not) created, not a transaction status change.
 *
 * <p>No Paystack behaviour is exercised here; PaystackService is replaced with a
 * @MockitoBean only so the application context can supply the bean (the dispute
 * service depends transitively on it).
 *
 * <p>Stage 2 (resolving a dispute) is a separate stage in this same batch.
 * @SpringBootTest against H2 with @Transactional per-test rollback.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class DisputeCreationTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");

    @Autowired
    private DisputeService disputeService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;
    private User stranger;

    @BeforeEach
    void setUp() {
        buyer = persistUser("dispute-buyer@example.com", "Dispute Buyer", UserRole.BUYER);
        seller = persistUser("dispute-seller@example.com", "Dispute Seller", UserRole.SELLER);
        stranger = persistUser("dispute-stranger@example.com", "Dispute Stranger", UserRole.BUYER);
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
        tx.setItemDescription("An item used only for dispute-creation testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
        tx.setStatus(status);
        return transactionRepository.save(tx);
    }

    // ── Raising a dispute ───────────────────────────────────────────────

    @Test
    @DisplayName("Buyer raises a dispute on a DELIVERED transaction: a dispute is created, OPEN, and the transaction status is unchanged")
    void createDispute_fromDelivered_byBuyer_succeeds() {
        Transaction tx = persistTransaction(TransactionStatus.DELIVERED);

        Dispute d = disputeService.createDispute(
                tx.getId(), buyer, "Item not as described", DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED);

        assertEquals(DisputeStatus.OPEN, d.getStatus(),
                "a newly raised dispute must be OPEN");
        assertEquals(buyer.getId(), d.getRaisedBy().getId(),
                "the dispute must record who raised it");
        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.DELIVERED, after.getStatus(),
                "raising a dispute must NOT change the transaction status");
    }

    @Test
    @DisplayName("Seller raises a dispute on a PAID transaction: allowed")
    void createDispute_fromPaid_bySeller_succeeds() {
        Transaction tx = persistTransaction(TransactionStatus.PAID);

        Dispute d = disputeService.createDispute(
                tx.getId(), seller, "Buyer will not confirm receipt", null);

        assertEquals(DisputeStatus.OPEN, d.getStatus(),
                "a seller may raise a dispute on a PAID transaction");
        assertEquals(seller.getId(), d.getRaisedBy().getId(),
                "the dispute must record the seller as the raiser");
    }

    @Test
    @DisplayName("Raising a dispute on a COMPLETED transaction is refused (escrow already released)")
    void createDispute_fromCompleted_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.COMPLETED);

        assertThrows(InvalidStateException.class,
                () -> disputeService.createDispute(
                        tx.getId(), buyer, "too late", DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED),
                "a COMPLETED transaction has no held escrow, so it cannot be disputed");
    }

    @Test
    @DisplayName("A stranger cannot raise a dispute on someone else's transaction")
    void createDispute_byStranger_throwsAccessDenied() {
        Transaction tx = persistTransaction(TransactionStatus.DELIVERED);

        assertThrows(AccessDeniedException.class,
                () -> disputeService.createDispute(
                        tx.getId(), stranger, "not mine", DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED),
                "only the buyer or seller on the transaction may raise a dispute");
    }

    @Test
    @DisplayName("Raising a second dispute while one is already active is refused")
    void createDispute_withActiveDispute_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.DELIVERED);
        // First dispute — succeeds and is now active (OPEN).
        disputeService.createDispute(
                tx.getId(), buyer, "first dispute", DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED);

        // Second dispute on the same transaction — refused.
        assertThrows(InvalidStateException.class,
                () -> disputeService.createDispute(
                        tx.getId(), seller, "second dispute", null),
                "a transaction may only have one active dispute at a time");
    }

    // ── Seller timing gate (Stage 4) ────────────────────────────────────

    @Test
    @DisplayName("A courier seller cannot raise a dispute before the delivery grace has been warned")
    void createDispute_courierSeller_beforeWarning_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED); // courier, warnedAt null
        assertThrows(InvalidStateException.class,
                () -> disputeService.createDispute(
                        tx.getId(), seller, "Buyer will not confirm", null),
                "a courier seller may not raise a dispute while the delivery grace is still running");
    }

    @Test
    @DisplayName("A courier seller can raise a dispute once the delivery grace has been warned")
    void createDispute_courierSeller_afterWarning_succeeds() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        tx.setGraceExpiryWarnedAt(Instant.now()); // the grace has lapsed and been warned
        transactionRepository.save(tx);

        Dispute d = disputeService.createDispute(
                tx.getId(), seller, "Buyer will not confirm", null);

        assertNotNull(d.getId(),
                "once the grace is warned, the seller may raise a dispute");
        assertEquals(seller.getId(), d.getRaisedBy().getId(),
                "the dispute must record the seller as the raiser");
    }

    @Test
    @DisplayName("A PICKUP seller can raise a dispute even before any warning — PICKUP has no delivery grace")
    void createDispute_pickupSeller_beforeWarning_succeeds() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        tx.setDeliveryMode(DeliveryMode.PICKUP); // no delivery grace
        transactionRepository.save(tx);

        Dispute d = disputeService.createDispute(
                tx.getId(), seller, "Buyer will not collect", null);

        assertNotNull(d.getId(),
                "a PICKUP seller is not gated by the delivery-grace warning");
        assertEquals(seller.getId(), d.getRaisedBy().getId(),
                "the dispute must record the seller as the raiser");
    }

    @Test
    @DisplayName("The buyer can raise a dispute during the delivery grace — the seller gate never applies to the buyer")
    void createDispute_buyer_duringGrace_succeeds() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED); // courier, warnedAt null
        Dispute d = disputeService.createDispute(
                tx.getId(), buyer, "It arrived damaged", DisputeReasonType.DELIVERED_DAMAGED);

        assertNotNull(d.getId(),
                "the buyer may dispute during the grace — the seller gate does not apply to them");
        assertEquals(buyer.getId(), d.getRaisedBy().getId(),
                "the dispute must record the buyer as the raiser");
    }
}