package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeReasonType;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.DisputeRepository;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stage 6 of the inspection-window feature — the shared countdown/banner data
 * builder (EscrowEngineService.countdownFor) that feeds both the buyer and seller
 * detail pages.
 *
 * <p>These tests pin the two rules the builder enforces (the pre-warning grace
 * countdown is warned-modes-only and suppressed while a dispute is active; the
 * courier auto-completion timer is likewise dispute-suppressed) plus the ordinary
 * states: a warned-mode grace countdown before the warning, a courier auto-
 * completion timer after it, and the inspection-window countdown/flag once the
 * buyer has confirmed.
 *
 * <p>@Transactional per-test rollback.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class CountdownInfoTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");

    @Autowired
    private EscrowEngineService escrowEngineService;

    @Autowired
    private TransactionRepository transactionRepository;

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
        buyer = persistUser("countdown-buyer@example.com", "Countdown Buyer", UserRole.BUYER);
        seller = persistUser("countdown-seller@example.com", "Countdown Seller", UserRole.SELLER);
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

    /** A DISPATCHED transaction in the given mode, deadline in the future (so the
     *  grace is still running), not yet warned. */
    private Transaction persistDispatched(DeliveryMode mode) {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for countdown testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(mode);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(2));
        tx.setStatus(TransactionStatus.DISPATCHED);
        return transactionRepository.save(tx);
    }

    /** A DELIVERED (inspecting) transaction whose buyer confirmed `hoursAgo` ago. */
    private Transaction persistDelivered(long hoursAgo) {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for countdown testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(2));
        tx.setStatus(TransactionStatus.DELIVERED);
        tx.setDeliveredAt(Instant.now().minus(hoursAgo, ChronoUnit.HOURS));
        return transactionRepository.save(tx);
    }

    private void addActiveDispute(Transaction tx) {
        Dispute d = new Dispute();
        d.setTransaction(tx);
        d.setRaisedBy(buyer);
        d.setReason("Active dispute");
        d.setReasonType(DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED);
        d.setStatus(DisputeStatus.UNDER_REVIEW);
        d.setOutcome(DisputeOutcome.PENDING);
        d.setResponseDeadline(Instant.now().plusSeconds(3600));
        disputeRepository.save(d);
    }

    // ── 1 — Warned-mode grace countdown is set before the warning ──────

    @Test
    @DisplayName("A courier deal in its grace (not warned, no dispute) has a grace countdown")
    void graceCountdown_setForCourierInGrace() {
        Transaction tx = persistDispatched(DeliveryMode.STANDARD_COURIER);

        EscrowEngineService.CountdownInfo c = escrowEngineService.countdownFor(tx);

        assertNotNull(c.graceCountdownMillis(), "a courier deal in its grace must have a grace countdown");
        assertNotNull(c.graceCountdownText(), "the grace countdown must carry a human string");
        assertNull(c.autoCompleteMillis(), "no auto-completion timer before the warning");
        assertFalse(c.graceWarned(), "graceWarned must be false before the warning");
        assertEquals(EscrowEngineService.CountdownPhase.GRACE, c.phase(),
                "a courier deal in its grace is in the GRACE phase");
    }

    // ── 2 — PICKUP gets no grace countdown (Catch 2) ───────────────────

    @Test
    @DisplayName("A PICKUP deal has no grace countdown — it has no delivery grace")
    void graceCountdown_nullForPickup() {
        Transaction tx = persistDispatched(DeliveryMode.PICKUP);

        EscrowEngineService.CountdownInfo c = escrowEngineService.countdownFor(tx);

        assertNull(c.graceCountdownMillis(),
                "PICKUP has no delivery grace, so no grace countdown");
        assertNull(c.graceCountdownText(),
                "PICKUP must not carry a grace countdown string");
        assertEquals(EscrowEngineService.CountdownPhase.NONE, c.phase(),
                "a PICKUP deal has no countdown card (NONE)");
    }

    // ── 3 — An active dispute suppresses the grace countdown (Catch 1) ──

    @Test
    @DisplayName("A courier deal in its grace but under an active dispute has NO grace countdown")
    void graceCountdown_suppressedWhileDisputed() {
        Transaction tx = persistDispatched(DeliveryMode.STANDARD_COURIER);
        addActiveDispute(tx);

        EscrowEngineService.CountdownInfo c = escrowEngineService.countdownFor(tx);

        assertNull(c.graceCountdownMillis(),
                "an active dispute must suppress the grace countdown");
        assertNull(c.autoCompleteMillis(),
                "an active dispute must suppress the auto-completion timer");
        assertEquals(EscrowEngineService.CountdownPhase.NONE, c.phase(),
                "a disputed pre-warning deal shows no countdown card (NONE) — the dispute card governs");
    }

    // ── 4 — Warned courier deal has the auto-completion timer ──────────

    @Test
    @DisplayName("A warned courier deal (no dispute) has the 24-hour auto-completion timer")
    void autoComplete_setForWarnedCourier() {
        Transaction tx = persistDispatched(DeliveryMode.STANDARD_COURIER);
        tx.setGraceExpiryWarnedAt(Instant.now()); // warned just now
        transactionRepository.save(tx);

        EscrowEngineService.CountdownInfo c = escrowEngineService.countdownFor(tx);

        assertTrue(c.graceWarned(), "graceWarned must be true once the warning has fired");
        assertNotNull(c.autoCompleteMillis(),
                "a warned courier deal must have the auto-completion timer");
        assertNull(c.graceCountdownMillis(),
                "the pre-warning grace countdown must be gone once warned");
        assertEquals(EscrowEngineService.CountdownPhase.WARNED_COURIER, c.phase(),
                "a warned courier deal is in the WARNED_COURIER phase");
    }

    // ── 4b — A warned LOCAL_DISPATCH deal has NO auto-completion timer ──

    @Test
    @DisplayName("A warned local-dispatch deal has no auto-completion timer — it never auto-completes")
    void autoComplete_nullForWarnedLocalDispatch() {
        Transaction tx = persistDispatched(DeliveryMode.LOCAL_DISPATCH);
        tx.setGraceExpiryWarnedAt(Instant.now());
        transactionRepository.save(tx);

        EscrowEngineService.CountdownInfo c = escrowEngineService.countdownFor(tx);

        assertTrue(c.graceWarned(), "graceWarned must be true (it was warned)");
        assertNull(c.autoCompleteMillis(),
                "local-dispatch never auto-completes, so no auto-completion timer");
        assertEquals(EscrowEngineService.CountdownPhase.WARNED_NO_TIMER, c.phase(),
                "a warned local-dispatch deal is in the WARNED_NO_TIMER phase");
    }

    // ── 5 — DELIVERED has the inspection countdown and open flag ───────

    @Test
    @DisplayName("A DELIVERED deal inside its window has an inspection countdown and inspectionWindowOpen true")
    void inspectionCountdown_setAndOpenWhenDelivered() {
        Transaction tx = persistDelivered(1); // 1h ago, well inside the 48h window

        EscrowEngineService.CountdownInfo c = escrowEngineService.countdownFor(tx);

        assertNotNull(c.inspectionCountdownMillis(),
                "a DELIVERED deal in its window must have an inspection countdown");
        assertNotNull(c.inspectionCountdownText(),
                "the inspection countdown must carry a human string");
        assertTrue(c.inspectionWindowOpen(),
                "inspectionWindowOpen must be true inside the window");
        assertEquals(EscrowEngineService.CountdownPhase.INSPECTION, c.phase(),
                "a DELIVERED deal in its window is in the INSPECTION phase");
    }

    // ── 6 — Past the inspection window: no countdown, open false ───────

    @Test
    @DisplayName("A DELIVERED deal past its window has no inspection countdown and inspectionWindowOpen false")
    void inspectionCountdown_goneAndClosedWhenExpired() {
        Transaction tx = persistDelivered(49); // 49h ago, past the 48h window

        EscrowEngineService.CountdownInfo c = escrowEngineService.countdownFor(tx);

        assertNull(c.inspectionCountdownMillis(),
                "past the window there is no inspection countdown");
        assertFalse(c.inspectionWindowOpen(),
                "inspectionWindowOpen must be false once the window has passed");
        assertEquals(EscrowEngineService.CountdownPhase.NONE, c.phase(),
                "a DELIVERED deal past its window has no countdown card (NONE)");
    }
}