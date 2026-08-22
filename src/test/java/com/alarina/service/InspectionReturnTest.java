package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.exception.InvalidStateException;
import org.springframework.security.access.AccessDeniedException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeReasonType;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.DisputeRepository;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.paystack.PaystackService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stage 5 of the inspection-window feature — the buyer's "Request a Return/
 * Refund" during the inspection window.
 *
 * <p>The button raises a dispute behind the scenes, so the whole tested dispute
 * chain is reused. The service method raiseInspectionReturn adds only the guards
 * createDispute doesn't: it is buyer-only, the deal must be DELIVERED and still
 * within the inspection window (deliveredAt + INSPECTION_WINDOW_HOURS), and
 * NOT_DELIVERED is rejected because the buyer confirmed receipt. Everything else
 * — the active-dispute block, the in-flight mandated-return block, the pending-
 * cancellation block, the notifications — is enforced by createDispute, which the
 * wrapper delegates to.
 *
 * <p>These six tests cover the wrapper's own guards and prove the delegation:
 * a valid in-window request creates a dispute; and it is refused when outside the
 * window, when not DELIVERED, when the caller isn't the buyer, when the category
 * is NOT_DELIVERED, and when an active dispute already exists (the last proving
 * the delegated guard fires).
 *
 * <p>@Transactional per-test rollback, matching the other service tests. The
 * wrapper's @Transactional and its internal call to createDispute join the test
 * transaction; the writes are visible to the assertions and rolled back after.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class InspectionReturnTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");

    @Autowired
    private DisputeService disputeService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private EscrowRecordRepository escrowRecordRepository;

    @Autowired
    private DisputeRepository disputeRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;

    @BeforeEach
    void setUp() {
        buyer = persistUser("return-buyer@example.com", "Return Buyer", UserRole.BUYER);
        seller = persistUser("return-seller@example.com", "Return Seller", UserRole.SELLER);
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

    /** A DELIVERED (inspecting) transaction whose buyer confirmed `hoursAgo` ago. */
    private Transaction persistDeliveredTransaction(long hoursAgo) {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for inspection-return testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
        tx.setStatus(TransactionStatus.DELIVERED);
        tx.setDeliveredAt(Instant.now().minus(hoursAgo, ChronoUnit.HOURS));
        return transactionRepository.save(tx);
    }

    /** A transaction in the given state (used for the not-DELIVERED guard). */
    private Transaction persistTransaction(TransactionStatus status) {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for inspection-return testing.");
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

    private Dispute persistDispute(Transaction tx, User raisedBy, DisputeStatus status) {
        Dispute d = new Dispute();
        d.setTransaction(tx);
        d.setRaisedBy(raisedBy);
        d.setReason("Test dispute reason");
        d.setReasonType(DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED);
        d.setStatus(status);
        d.setOutcome(DisputeOutcome.PENDING);
        d.setResponseDeadline(Instant.now().minus(1, ChronoUnit.DAYS));
        return disputeRepository.save(d);
    }

    // ── 1 — A valid in-window request creates a dispute ────────────────

    @Test
    @DisplayName("A buyer's return request inside the inspection window creates a dispute")
    void inspectionReturn_withinWindow_createsDispute() {
        Transaction tx = persistDeliveredTransaction(1); // 1h ago, within the 48h window
        persistHeldEscrow(tx);

        Dispute created = disputeService.raiseInspectionReturn(
                tx.getId(), buyer, "The screen is cracked", DisputeReasonType.DELIVERED_DAMAGED);

        // A dispute now exists on the transaction (which the inspection monitor
        // will pause on — proven in Stage 3).
        List<Dispute> disputes = disputeRepository.findByTransaction(tx);
        assertEquals(1, disputes.size(),
                "a return request in the window must create exactly one dispute");
        assertEquals(created.getId(), disputes.get(0).getId(),
                "the returned dispute must be the one persisted");
        assertEquals(buyer.getId(), created.getRaisedBy().getId(),
                "the dispute is raised by the buyer");
        assertEquals(DisputeReasonType.DELIVERED_DAMAGED, created.getReasonType(),
                "the chosen category is recorded on the dispute");
    }

    // ── 2 — Outside the window is refused ──────────────────────────────

    @Test
    @DisplayName("A return request after the inspection window has ended is refused")
    void inspectionReturn_outsideWindow_throwsInvalidState() {
        Transaction tx = persistDeliveredTransaction(49); // 49h ago, past the 48h window
        persistHeldEscrow(tx);

        assertThrows(InvalidStateException.class,
                () -> disputeService.raiseInspectionReturn(
                        tx.getId(), buyer, "Too late", DisputeReasonType.DELIVERED_DAMAGED),
                "a return request past the inspection window must be refused");
        assertTrue(disputeRepository.findByTransaction(tx).isEmpty(),
                "no dispute may be created for a late request");
    }

    // ── 3 — Not DELIVERED is refused ───────────────────────────────────

    @Test
    @DisplayName("A return request on a transaction that is not in the inspection window is refused")
    void inspectionReturn_notDelivered_throwsInvalidState() {
        Transaction tx = persistTransaction(TransactionStatus.DISPATCHED);
        persistHeldEscrow(tx);

        assertThrows(InvalidStateException.class,
                () -> disputeService.raiseInspectionReturn(
                        tx.getId(), buyer, "Not inspecting yet", DisputeReasonType.DELIVERED_DAMAGED),
                "a return request is only valid during the inspection window (DELIVERED)");
        assertTrue(disputeRepository.findByTransaction(tx).isEmpty(),
                "no dispute may be created outside the inspection state");
    }

    // ── 4 — A non-buyer is refused ─────────────────────────────────────

    @Test
    @DisplayName("Only the buyer can request an inspection-window return")
    void inspectionReturn_bySeller_throwsAccessDenied() {
        Transaction tx = persistDeliveredTransaction(1);
        persistHeldEscrow(tx);

        assertThrows(AccessDeniedException.class,
                () -> disputeService.raiseInspectionReturn(
                        tx.getId(), seller, "Seller trying", DisputeReasonType.DELIVERED_DAMAGED),
                "the seller cannot raise the buyer's inspection-window return");
        assertTrue(disputeRepository.findByTransaction(tx).isEmpty(),
                "no dispute may be created by a non-buyer");
    }

    // ── 5 — NOT_DELIVERED is refused (the item was received) ───────────

    @Test
    @DisplayName("A return request with the 'not delivered' category is refused — the buyer confirmed receipt")
    void inspectionReturn_notDeliveredCategory_throwsInvalidState() {
        Transaction tx = persistDeliveredTransaction(1);
        persistHeldEscrow(tx);

        assertThrows(InvalidStateException.class,
                () -> disputeService.raiseInspectionReturn(
                        tx.getId(), buyer, "Claiming not delivered", DisputeReasonType.NOT_DELIVERED),
                "NOT_DELIVERED is invalid here — the buyer confirmed receipt of the item");
        assertTrue(disputeRepository.findByTransaction(tx).isEmpty(),
                "no dispute may be created for a NOT_DELIVERED inspection return");
    }

    // ── 6 — An existing active dispute is refused (delegation) ─────────

    @Test
    @DisplayName("A return request is refused when an active dispute already exists (the delegated guard fires)")
    void inspectionReturn_withExistingActiveDispute_throwsInvalidState() {
        Transaction tx = persistDeliveredTransaction(1);
        persistHeldEscrow(tx);
        // An active dispute already on the transaction — createDispute's one-active-
        // dispute guard must refuse the second, proving the wrapper delegates to it.
        persistDispute(tx, buyer, DisputeStatus.UNDER_REVIEW);

        assertThrows(InvalidStateException.class,
                () -> disputeService.raiseInspectionReturn(
                        tx.getId(), buyer, "Second one", DisputeReasonType.DELIVERED_DAMAGED),
                "a return request must be refused when an active dispute already exists");
        // Still exactly the one pre-existing dispute — no second was created.
        assertEquals(1, disputeRepository.findByTransaction(tx).size(),
                "no second dispute may be created while one is active");
    }
}