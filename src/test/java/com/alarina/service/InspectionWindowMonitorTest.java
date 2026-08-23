package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeReasonType;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.ReturnStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.DisputeRepository;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.ReturnRequestRepository;
import com.alarina.repository.TransactionFeeRepository;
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
 * Stage 3 of the inspection-window feature — the monitors that complete a deal
 * after its window elapses.
 *
 * <p>The new post-confirmation monitor (runPostConfirmationInspectionMonitor)
 * is the keystone: after the buyer confirms receipt the deal sits in DELIVERED
 * (inspecting) with the escrow HELD, and this monitor completes it — releasing
 * the funds — once the inspection window has passed with no problem raised. It
 * skips two cases, reusing the exact exclusions the older DISPATCHED monitor
 * uses: a deal with an active dispute (an inspection-window return is raised AS
 * a dispute, so completion pauses while an admin decides it), and a deal with an
 * in-progress dispute-mandated return (escrow must not release while the buyer
 * ships the item back).
 *
 * <p>Tests 1-4 cover the new monitor: it completes an expired inspecting deal,
 * leaves one still inside its window, and is paused by either an active dispute
 * or an in-flight mandated return. Tests 5-8 cover the OLDER monitor's two-stage
 * grace-expiry flow: past the delivery grace it WARNS a courier deal rather than
 * completing it, stamping graceExpiryWarnedAt and leaving it DISPATCHED (test 5,
 * Stage A); a courier deal warned more than the 24-hour countdown ago is then
 * auto-completed and released (test 6, Stage B); a LOCAL_DISPATCH deal, even
 * warned longer ago, is never auto-completed — the courier-only filter lives in
 * Stage B, so it stays held until someone acts (test 7); and a courier deal
 * warned less than 24 hours ago is not yet completed (test 8, the countdown
 * timing).
 *
 * <p>Note on delivery modes: only STANDARD_COURIER and LOCAL_DISPATCH confirms
 * enter the DELIVERED (inspecting) hold. PICKUP never reaches this state —
 * confirmPickupCollection completes immediately, which is correct by design: the
 * collection code is handed over only after the buyer inspects the item in person
 * at handover, so the inspection has already happened. The new monitor therefore
 * needs no delivery-mode filter — every deal it sees was explicitly confirmed by
 * the buyer, which is itself the proof of receipt.
 *
 * <p>Note on the day-boundary math (tests 5-8): the threshold is computed in WAT
 * while the fixtures use LocalDate.now() in the machine zone. These coincide on a
 * WAT machine and skew about an hour on a UTC runner — harmless at the ~24-hour
 * margins used here. The offsets are deliberately not tighter than that.
 *
 * <p>@Transactional per-test rollback. The monitor calls completeTransaction with
 * default (REQUIRED) propagation, which joins the test transaction — so the
 * completion's writes are visible to the assertions and rolled back after.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class InspectionWindowMonitorTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");

    @Autowired
    private EscrowEngineService escrowEngineService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private EscrowRecordRepository escrowRecordRepository;

    @Autowired
    private TransactionFeeRepository transactionFeeRepository;

    @Autowired
    private DisputeRepository disputeRepository;

    @Autowired
    private ReturnRequestRepository returnRequestRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;

    @BeforeEach
    void setUp() {
        buyer = persistUser("monitor-buyer@example.com", "Monitor Buyer", UserRole.BUYER);
        seller = persistUser("monitor-seller@example.com", "Monitor Seller", UserRole.SELLER);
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
        tx.setItemDescription("An item used only for inspection-monitor testing.");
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

    /** A DISPATCHED transaction whose delivery deadline was `daysAgo` days ago. */
    private Transaction persistDispatchedWithDeadlineDaysAgo(long daysAgo) {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for inspection-monitor testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().minusDays(daysAgo));
        tx.setStatus(TransactionStatus.DISPATCHED);
        return transactionRepository.save(tx);
    }

    private EscrowRecord persistHeldEscrow(Transaction tx) {
        EscrowRecord e = new EscrowRecord();
        e.setTransaction(tx);
        e.setHeldAmount(tx.getAgreedAmount());
        e.setStatus(EscrowStatus.HELD);
        return escrowRecordRepository.save(e);
    }

    /** A dispute on the transaction, raised by the given user. Buyer-raised
     *  disputes carry a reasonType (the delivered-signal); these tests raise
     *  as the buyer, so the type is set. */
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

    // ── 1 — Completes an expired inspecting deal (the completion path) ──

    @Test
    @DisplayName("An inspecting deal past its window (no dispute, no return) is completed: COMPLETED, escrow RELEASED, fee rows written")
    void monitor_pastWindow_noBlockers_completes() {
        Transaction tx = persistDeliveredTransaction(49); // 49h ago > 48h window
        persistHeldEscrow(tx);

        escrowEngineService.runPostConfirmationInspectionMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.COMPLETED, after.getStatus(),
                "an inspecting deal past its window must be completed by the monitor");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.RELEASED, escrow.getStatus(),
                "completing the deal must release the escrow to the seller");
        assertFalse(transactionFeeRepository.findByTransaction(tx).isEmpty(),
                "completion must write the fee rows");
    }

    // ── 2 — Leaves a deal still inside its window ──────────────────────

    @Test
    @DisplayName("An inspecting deal still inside its window is left untouched")
    void monitor_insideWindow_leftUntouched() {
        Transaction tx = persistDeliveredTransaction(1); // 1h ago < 48h window
        persistHeldEscrow(tx);

        escrowEngineService.runPostConfirmationInspectionMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.DELIVERED, after.getStatus(),
                "a deal still inside its inspection window must not be completed yet");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "the escrow must stay HELD while the window is still running");
    }

    // ── 3 — An active dispute pauses completion (the Stage-5 guarantee) ─

    @Test
    @DisplayName("An inspecting deal past its window is NOT completed while a dispute is active")
    void monitor_pastWindow_withActiveDispute_leftUntouched() {
        Transaction tx = persistDeliveredTransaction(49);
        persistHeldEscrow(tx);
        // A buyer-raised active dispute — this is how an inspection-window return
        // is raised (Stage 5), so an open one must pause auto-completion.
        persistDispute(tx, buyer, DisputeStatus.UNDER_REVIEW);

        escrowEngineService.runPostConfirmationInspectionMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.DELIVERED, after.getStatus(),
                "a deal with an active dispute must not be auto-completed — the dispute governs it");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "the escrow must stay HELD while a dispute is active");
    }

    // ── 4 — An in-flight mandated return pauses completion ──────────────

    @Test
    @DisplayName("An inspecting deal past its window is NOT completed while a dispute-mandated return is in progress")
    void monitor_pastWindow_withInFlightMandatedReturn_leftUntouched() {
        Transaction tx = persistDeliveredTransaction(49);
        persistHeldEscrow(tx);
        // A RESOLVED dispute (so the active-dispute filter passes it) with a linked
        // mandated return still in progress (REQUESTED) — escrow must not release
        // while the buyer is shipping the item back.
        Dispute resolved = persistDispute(tx, buyer, DisputeStatus.RESOLVED);
        ReturnRequest mandated = new ReturnRequest();
        mandated.setTransaction(tx);
        mandated.setDispute(resolved);
        mandated.setReason("Mandated return from a resolved dispute");
        mandated.setStatus(ReturnStatus.REQUESTED);
        returnRequestRepository.save(mandated);

        escrowEngineService.runPostConfirmationInspectionMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.DELIVERED, after.getStatus(),
                "a deal with an in-flight mandated return must not be auto-completed");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "the escrow must stay HELD until the mandated return completes");
    }

    // ── 5 — Stage A: past-grace courier deal is WARNED, not completed ────

    @Test
    @DisplayName("Stage A: a courier deal past the delivery grace is WARNED, not completed — stamped and left DISPATCHED")
    void oldMonitor_pastGrace_warnsNotCompletes() {
        // Under the two-stage flow, passing the 72-hour grace no longer completes
        // the deal in one run. Stage A stamps graceExpiryWarnedAt and leaves the
        // deal DISPATCHED with the escrow HELD; completion is Stage B's job, 24h
        // after the warning (see the next test). Deadline 4 days ago is safely
        // past the grace threshold (base = 3 days ago 00:00 WAT, +72h = today
        // 00:00, already passed).
        Transaction tx = persistDispatchedWithDeadlineDaysAgo(4);
        persistHeldEscrow(tx);

        escrowEngineService.runInspectionWindowMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.DISPATCHED, after.getStatus(),
                "past the grace, Stage A warns but must not complete the deal");
        assertNotNull(after.getGraceExpiryWarnedAt(),
                "Stage A must stamp graceExpiryWarnedAt when it warns");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "the escrow must stay HELD after the warning — funds release only at Stage B");
    }

    // ── 6 — Stage B: a courier deal completes 24h after the warning ──

    @Test
    @DisplayName("Stage B: a courier deal warned more than 24 hours ago is auto-completed and the escrow released")
    void oldMonitor_courierWarnedOver24hAgo_autoCompletes() {
        // A courier deal already warned more than AUTO_COMPLETE_WARNING_HOURS ago,
        // still with no action → Stage B completes it and releases the funds. The
        // deadline being past the grace matters only for Stage A; here the timer
        // is graceExpiryWarnedAt + 24h, which we backdate so the countdown has
        // elapsed.
        Transaction tx = persistDispatchedWithDeadlineDaysAgo(4);
        persistHeldEscrow(tx);
        tx.setGraceExpiryWarnedAt(Instant.now().minus(25, ChronoUnit.HOURS));
        transactionRepository.save(tx);

        escrowEngineService.runInspectionWindowMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.COMPLETED, after.getStatus(),
                "past the 24-hour countdown, the buyer-silent courier deal must be auto-completed");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.RELEASED, escrow.getStatus(),
                "Stage B must release the escrow to the seller");
    }

    // ── 7 — Stage B holds LOCAL_DISPATCH: warned, but never auto-completed ──

    @Test
    @DisplayName("Stage B: a LOCAL_DISPATCH deal warned more than 24 hours ago is NOT auto-completed — it stays held")
    void oldMonitor_localDispatchWarnedOver24hAgo_staysHeld() {
        // The courier-only filter lives in Stage B: LOCAL_DISPATCH is warned in
        // Stage A but never auto-completed, preserving the "never automatically"
        // promise shown to those buyers. Even warned >24h ago, it stays DISPATCHED.
        Transaction tx = persistDispatchedWithDeadlineDaysAgo(4);
        tx.setDeliveryMode(DeliveryMode.LOCAL_DISPATCH);
        transactionRepository.save(tx);
        persistHeldEscrow(tx);
        tx.setGraceExpiryWarnedAt(Instant.now().minus(25, ChronoUnit.HOURS));
        transactionRepository.save(tx);

        escrowEngineService.runInspectionWindowMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.DISPATCHED, after.getStatus(),
                "LOCAL_DISPATCH must never auto-complete — it stays held until someone acts");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "the escrow must stay HELD for a warned LOCAL_DISPATCH deal");
    }

    // ── 8 — Stage B timing: within 24h of the warning, not yet completed ──

    @Test
    @DisplayName("Stage B: a courier deal warned less than 24 hours ago is not yet auto-completed")
    void oldMonitor_courierWarnedUnder24hAgo_notYetCompleted() {
        // The 24-hour countdown runs from the warning. Warned only 1 hour ago →
        // still inside the countdown → not completed yet.
        Transaction tx = persistDispatchedWithDeadlineDaysAgo(4);
        persistHeldEscrow(tx);
        tx.setGraceExpiryWarnedAt(Instant.now().minus(1, ChronoUnit.HOURS));
        transactionRepository.save(tx);

        escrowEngineService.runInspectionWindowMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertEquals(TransactionStatus.DISPATCHED, after.getStatus(),
                "within the 24-hour countdown, the deal must not be auto-completed yet");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "the escrow must stay HELD while the countdown is still running");
    }
}