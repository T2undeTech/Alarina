package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Notification;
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
import com.alarina.repository.NotificationRepository;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stage 4 of the inspection-window feature — Stage A of the grace-expiry flow:
 * the warning the monitor sends when the delivery grace lapses with neither
 * party acting.
 *
 * <p>Where InspectionWindowMonitorTest covers the STATE changes of both monitor
 * stages, this file covers Stage A's NOTIFICATION behaviour: it warns both
 * warned modes with mode-aware text (STANDARD_COURIER hears the 24-hour auto-
 * completion; LOCAL_DISPATCH hears "held until someone acts"), it fires exactly
 * once (a second monitor run sends no further warnings), and it skips a deal it
 * would never complete (one already under an active dispute).
 *
 * <p>@Transactional per-test rollback. The monitor's warnGraceExpiry runs with
 * default (REQUIRED) propagation and joins the test transaction, so the stamped
 * timestamp and the written notifications are visible to the assertions; the
 * second run in the fires-once test sees the stamped timestamp (Hibernate
 * flushes before the re-query) and skips.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class GraceExpiryWarningTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");
    private static final String WARNING_TITLE = "Delivery grace period ended";

    @Autowired
    private EscrowEngineService escrowEngineService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private EscrowRecordRepository escrowRecordRepository;

    @Autowired
    private DisputeRepository disputeRepository;

    @Autowired
    private NotificationRepository notificationRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;

    @BeforeEach
    void setUp() {
        buyer = persistUser("warn-buyer@example.com", "Warn Buyer", UserRole.BUYER);
        seller = persistUser("warn-seller@example.com", "Warn Seller", UserRole.SELLER);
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

    /** A DISPATCHED transaction past the delivery grace (deadline 4 days ago), in
     *  the given delivery mode, not yet warned. */
    private Transaction persistPastGraceDispatched(DeliveryMode mode) {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for grace-expiry-warning testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(mode);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().minusDays(4));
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

    /** Counts grace-expiry warnings for a recipient (by title), so other
     *  notifications the flow might create are not counted. */
    private long warningCount(User recipient) {
        List<Notification> all = notificationRepository.findByRecipient(recipient);
        return all.stream()
                .filter(n -> WARNING_TITLE.equals(n.getTitle()))
                .count();
    }

    private Notification firstWarning(User recipient) {
        return notificationRepository.findByRecipient(recipient).stream()
                .filter(n -> WARNING_TITLE.equals(n.getTitle()))
                .findFirst()
                .orElseThrow();
    }

    // ── 1 — Stage A warns a courier deal (24-hour text) ────────────────

    @Test
    @DisplayName("Stage A warns a courier deal: both parties notified with the 24-hour auto-completion message")
    void stageA_courier_warnsBothParties_with24hText() {
        Transaction tx = persistPastGraceDispatched(DeliveryMode.STANDARD_COURIER);
        persistHeldEscrow(tx);

        escrowEngineService.runInspectionWindowMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertNotNull(after.getGraceExpiryWarnedAt(), "Stage A must stamp graceExpiryWarnedAt");
        assertEquals(1, warningCount(buyer), "the buyer must be warned once");
        assertEquals(1, warningCount(seller), "the seller must be warned once");

        // The courier text mentions the automatic completion.
        assertTrue(firstWarning(buyer).getBody().contains("complete automatically"),
                "a courier warning must mention automatic completion");
    }

    // ── 2 — Stage A warns a local-dispatch deal (held text) ────────────

    @Test
    @DisplayName("Stage A warns a local-dispatch deal: both parties notified with the funds-stay-held message")
    void stageA_localDispatch_warnsBothParties_withHeldText() {
        Transaction tx = persistPastGraceDispatched(DeliveryMode.LOCAL_DISPATCH);
        persistHeldEscrow(tx);

        escrowEngineService.runInspectionWindowMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertNotNull(after.getGraceExpiryWarnedAt(), "Stage A must stamp graceExpiryWarnedAt");
        assertEquals(1, warningCount(buyer), "the buyer must be warned once");
        assertEquals(1, warningCount(seller), "the seller must be warned once");

        // The local-dispatch text promises the funds stay held and must NOT
        // threaten automatic completion.
        String body = firstWarning(buyer).getBody();
        assertTrue(body.contains("stay held"),
                "a local-dispatch warning must say the funds stay held");
        assertFalse(body.contains("complete automatically"),
                "a local-dispatch warning must not threaten automatic completion");
    }

    // ── 3 — Fires once: a second run sends no further warnings ─────────

    @Test
    @DisplayName("Stage A fires exactly once: a second monitor run sends no further grace warnings")
    void stageA_firesOnce_secondRunSendsNoMoreWarnings() {
        Transaction tx = persistPastGraceDispatched(DeliveryMode.STANDARD_COURIER);
        persistHeldEscrow(tx);

        escrowEngineService.runInspectionWindowMonitor();
        Instant firstWarnedAt = transactionRepository.findById(tx.getId())
                .orElseThrow().getGraceExpiryWarnedAt();
        assertNotNull(firstWarnedAt, "the first run must warn");
        assertEquals(1, warningCount(buyer), "one warning after the first run");

        // Second run — the deal is already warned, so it must be skipped: no new
        // notifications, and the timestamp is unchanged.
        escrowEngineService.runInspectionWindowMonitor();

        assertEquals(1, warningCount(buyer),
                "a second run must NOT send another warning (fires-once)");
        assertEquals(1, warningCount(seller),
                "a second run must NOT send another warning to the seller");
        assertEquals(firstWarnedAt, transactionRepository.findById(tx.getId())
                        .orElseThrow().getGraceExpiryWarnedAt(),
                "the warning timestamp must not change on a second run");
    }

    // ── 4 — Stage A skips a deal under an active dispute ───────────────

    @Test
    @DisplayName("Stage A does not warn a deal that already has an active dispute")
    void stageA_skipsDealWithActiveDispute() {
        Transaction tx = persistPastGraceDispatched(DeliveryMode.STANDARD_COURIER);
        persistHeldEscrow(tx);
        // An active dispute — Stage A must skip it (never warn a deal Stage B
        // wouldn't complete).
        Dispute d = new Dispute();
        d.setTransaction(tx);
        d.setRaisedBy(buyer);
        d.setReason("Active dispute");
        d.setReasonType(DisputeReasonType.DELIVERED_NOT_AS_DESCRIBED);
        d.setStatus(DisputeStatus.UNDER_REVIEW);
        d.setOutcome(DisputeOutcome.PENDING);
        d.setResponseDeadline(Instant.now().plusSeconds(3600));
        disputeRepository.save(d);

        escrowEngineService.runInspectionWindowMonitor();

        Transaction after = transactionRepository.findById(tx.getId()).orElseThrow();
        assertNull(after.getGraceExpiryWarnedAt(),
                "a deal under an active dispute must not be warned");
        assertEquals(0, warningCount(buyer),
                "no grace warning may be sent while a dispute is active");
    }
}