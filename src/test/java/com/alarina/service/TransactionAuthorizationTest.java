package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-backed integration tests for the AUTHORIZATION / party gates on
 * TransactionService — who is allowed to see and act on a transaction.
 *
 * <p>Three locks are proven:
 * <ul>
 *   <li>A STRANGER (a real user who is neither the buyer nor the seller on
 *       this deal, and not an admin) is turned away on every action — view,
 *       accept, reject, cancel, consent — because each method loads the
 *       transaction through findById, whose participant gate refuses them.</li>
 *   <li>The RIGHT PEOPLE get in: the buyer, the seller, and an admin can all
 *       view the transaction.</li>
 *   <li>Even an INSIDER is limited to their own ROLE: a seller can't cancel
 *       (that's the buyer's pre-acceptance exit), a buyer can't reject (that's
 *       the seller's).</li>
 * </ul>
 *
 * <p>Plus one list-scoping check: findForUser is the one path that does NOT go
 * through the findById gate (it's a direct query), so its safety rests on the
 * query scoping to the caller. We prove a stranger's list does not contain
 * someone else's transaction.
 *
 * <p>Same setup style as the lifecycle tests: @SpringBootTest against H2 with
 * @Transactional per-test rollback. Assertions check exception TYPES, not
 * message text.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class TransactionAuthorizationTest {

    @Autowired
    private TransactionService transactionService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private UserRepository userRepository;

    private User buyer;
    private User seller;
    private User stranger;   // a real user, but not on this deal, not admin
    private User admin;

    @BeforeEach
    void setUp() {
        buyer = persistUser("auth-buyer@example.com", "Auth Buyer", UserRole.BUYER);
        seller = persistUser("auth-seller@example.com", "Auth Seller", UserRole.SELLER);
        stranger = persistUser("auth-stranger@example.com", "Auth Stranger", UserRole.BUYER);
        admin = persistUser("auth-admin@example.com", "Auth Admin", UserRole.ADMIN);
    }

    /** A KYC-VERIFIED, enabled user in the given role. */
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
        tx.setItemDescription("An item used only for authorization testing.");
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

    // ══ Group A: a stranger is turned away on every action ══════════════════

    @Test
    @DisplayName("A stranger cannot view someone else's transaction")
    void view_byStranger_throwsAccessDenied() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        assertThrows(AccessDeniedException.class,
                () -> transactionService.findById(tx.getId(), stranger),
                "a user who is neither buyer, seller, nor admin must not see the transaction");
    }

    @Test
    @DisplayName("A stranger cannot accept someone else's transaction")
    void accept_byStranger_throwsAccessDenied() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        assertThrows(AccessDeniedException.class,
                () -> transactionService.acceptTransaction(tx.getId(), stranger),
                "a stranger is refused at the participant gate before any accept logic");
    }

    // ══ Payout gate: a seller needs a verified payout account to accept ══════

    @Test
    @DisplayName("A seller with no verified payout account cannot accept a transaction")
    void accept_bySellerWithoutPayoutAccount_throwsInvalidState() {
        // The fixture funds sellers by default; strip this seller's payout account
        // so they hit the gate. paystackRecipientCode == null means no verified
        // payout destination, so the accept must be refused.
        seller.setPaystackRecipientCode(null);
        userRepository.save(seller);

        Transaction unfundedSellerTransaction =
                persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        assertThrows(InvalidStateException.class,
                () -> transactionService.acceptTransaction(unfundedSellerTransaction.getId(), seller),
                "a seller without a verified payout account must be blocked from accepting");
    }

    @Test
    @DisplayName("A seller with a verified payout account can accept a transaction")
    void accept_bySellerWithPayoutAccount_succeeds() {
        // The fixture seller keeps its RCP_test_fixture recipient code, so the
        // payout gate passes and the accept moves the transaction to ACCEPTED.
        Transaction fundedSellerTransaction =
                persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        transactionService.acceptTransaction(fundedSellerTransaction.getId(), seller);

        Transaction acceptedTransaction =
                transactionRepository.findById(fundedSellerTransaction.getId()).orElseThrow();
        assertEquals(TransactionStatus.ACCEPTED, acceptedTransaction.getStatus(),
                "a seller with a verified payout account accepts normally (INITIATED -> ACCEPTED)");
    }

    @Test
    @DisplayName("A stranger cannot reject someone else's transaction")
    void reject_byStranger_throwsAccessDenied() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        assertThrows(AccessDeniedException.class,
                () -> transactionService.rejectTransaction(tx.getId(), stranger, "no"),
                "a stranger is refused at the participant gate before any reject logic");
    }

    @Test
    @DisplayName("A stranger cannot cancel someone else's transaction")
    void cancel_byStranger_throwsAccessDenied() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        assertThrows(AccessDeniedException.class,
                () -> transactionService.cancelTransaction(tx.getId(), stranger, "no"),
                "a stranger is refused at the participant gate before any cancel logic");
    }

    @Test
    @DisplayName("A stranger cannot record consent on someone else's transaction")
    void consent_byStranger_throwsAccessDenied() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.LOCAL_DISPATCH);
        assertThrows(AccessDeniedException.class,
                () -> transactionService.recordBuyerDispatchConsent(tx.getId(), stranger),
                "a stranger is refused at the participant gate before any consent logic");
    }

    // ══ Group B: the right people (and admin) can view ══════════════════════

    @Test
    @DisplayName("The buyer can view their own transaction")
    void view_byBuyer_succeeds() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        Transaction found = transactionService.findById(tx.getId(), buyer);
        assertEquals(tx.getId(), found.getId(),
                "the buyer on the transaction must be able to view it");
    }

    @Test
    @DisplayName("The seller can view their own transaction")
    void view_bySeller_succeeds() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        Transaction found = transactionService.findById(tx.getId(), seller);
        assertEquals(tx.getId(), found.getId(),
                "the seller on the transaction must be able to view it");
    }

    @Test
    @DisplayName("An admin can view any transaction")
    void view_byAdmin_succeeds() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        Transaction found = transactionService.findById(tx.getId(), admin);
        assertEquals(tx.getId(), found.getId(),
                "an admin must be able to view any transaction");
    }

    // ══ Group C: an insider is still limited to their own role ══════════════

    @Test
    @DisplayName("The seller cannot cancel an INITIATED transaction (that is the buyer's exit; seller uses Reject)")
    void cancel_initiatedBySeller_throwsAccessDenied() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        assertThrows(AccessDeniedException.class,
                () -> transactionService.cancelTransaction(tx.getId(), seller, "changed mind"),
                "before acceptance, only the buyer may cancel; the seller must use Reject");
    }

    @Test
    @DisplayName("The buyer cannot reject a transaction (only the seller can)")
    void reject_byBuyer_throwsAccessDenied() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);
        assertThrows(AccessDeniedException.class,
                () -> transactionService.rejectTransaction(tx.getId(), buyer, "no"),
                "only the seller may reject a transaction");
    }

    // ══ List scoping: findForUser only ever returns your own transactions ═══

    @Test
    @DisplayName("A user's transaction list contains their own deals but not a stranger's")
    void findForUser_returnsOnlyOwnTransactions() {
        Transaction tx = persist(TransactionStatus.INITIATED, DeliveryMode.STANDARD_COURIER);

        List<Long> buyerListIds = transactionService.findForUser(buyer)
                .stream().map(Transaction::getId).toList();
        assertTrue(buyerListIds.contains(tx.getId()),
                "the buyer's list must contain the transaction they are on");

        List<Long> strangerListIds = transactionService.findForUser(stranger)
                .stream().map(Transaction::getId).toList();
        assertFalse(strangerListIds.contains(tx.getId()),
                "a stranger's list must NOT contain a transaction they are not on");
    }
}