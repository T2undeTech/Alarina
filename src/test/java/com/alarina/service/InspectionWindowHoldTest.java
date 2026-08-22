package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.DisputeRepository;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.PayoutRepository;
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
 * Stage 1 of the inspection-window feature — confirming receipt opens the
 * inspection window instead of completing the deal.
 *
 * <p>Before this change, confirming receipt completed the transaction and
 * released the seller's funds in one step. Now it moves the transaction to
 * DELIVERED (which the system already treats as "inspecting") and stops there:
 * the escrow stays HELD, no payout is created, and no fee rows are written —
 * because the shared completion logic no longer runs at confirmation. The deal
 * will complete later (the inspection-window expiry monitor, a later stage).
 *
 * <p>These two tests lock the Stage-1 specifics the existing suite does not
 * cover: that confirming writes NO fee rows (the strongest proof completion did
 * not run), and that a seller-raised dispute still closes at confirmation
 * WITHOUT releasing funds (which also frees the one-dispute-per-deal slot so the
 * buyer can raise an inspection-window return later). The buyer-only and
 * from-DISPATCHED guards are already covered in EscrowDispatchCompletionTest and
 * are unchanged by Stage 1, so they are not duplicated here.
 *
 * <p>@Transactional per-test rollback, matching EscrowDispatchCompletionTest —
 * these are pure service-behaviour tests with no cross-transaction observation
 * needed, and confirmReceipt writes notifications that the rollback cleans up.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class InspectionWindowHoldTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");

    @Autowired
    private EscrowEngineService escrowEngineService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private EscrowRecordRepository escrowRecordRepository;

    @Autowired
    private PayoutRepository payoutRepository;

    @Autowired
    private TransactionFeeRepository transactionFeeRepository;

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
        buyer = persistUser("inspection-buyer@example.com", "Inspection Buyer", UserRole.BUYER);
        seller = persistUser("inspection-seller@example.com", "Inspection Seller", UserRole.SELLER);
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

    private Transaction persistDispatchedTransaction() {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for inspection-window testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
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

    /** A SELLER-raised active dispute — the "buyer won't confirm" grievance,
     *  which the buyer's confirmation resolves (unlike a buyer-raised dispute,
     *  which would block confirmation). Its reasonType is left null on purpose:
     *  the real createDispute sets a reason type only for buyer-raised disputes
     *  (a delivered-signal); a seller-raised dispute carries null, which the
     *  downstream reads as "no delivered-signal". */
    private Dispute persistSellerRaisedDispute(Transaction tx, DisputeStatus status) {
        Dispute d = new Dispute();
        d.setTransaction(tx);
        d.setRaisedBy(seller);
        d.setReason("Buyer has not confirmed receipt");
        d.setStatus(status);
        d.setOutcome(DisputeOutcome.PENDING);
        d.setResponseDeadline(Instant.now().minus(1, ChronoUnit.DAYS));
        return disputeRepository.save(d);
    }

    // ── Confirm opens the inspection hold (no completion, no fees) ──────

    @Test
    @DisplayName("Confirming receipt opens the inspection window: DELIVERED, escrow HELD, no payout, and no fee rows written")
    void confirmReceipt_opensInspectionHold_writesNoFees() {
        Transaction tx = persistDispatchedTransaction();
        persistHeldEscrow(tx);

        Transaction result = escrowEngineService.confirmReceipt(
                tx.getId(), buyer, null, "127.0.0.1");

        assertEquals(TransactionStatus.DELIVERED, result.getStatus(),
                "confirming receipt must open the inspection window (DELIVERED), not complete the deal");
        assertNotNull(result.getDeliveredAt(),
                "confirming receipt must stamp the inspection-start time");

        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "the escrow must stay HELD during inspection — funds not released at confirm");

        assertTrue(payoutRepository.findByTransaction(tx).isEmpty(),
                "no payout may be created at confirm");
        // The strongest proof the shared completion logic did NOT run: it always
        // records a buyer fee row (and, in the legacy model, a seller fee row).
        // None should exist yet.
        assertTrue(transactionFeeRepository.findByTransaction(tx).isEmpty(),
                "no fee rows may be written at confirm — fees are recorded only when the deal completes");
    }

    // ── A seller-raised dispute closes at confirm, funds stay held ──────

    @Test
    @DisplayName("A seller-raised dispute is resolved by the confirmation (FAVOUR_SELLER) but funds stay HELD and the deal only reaches DELIVERED")
    void confirmReceipt_withSellerDispute_closesDisputeButHoldsFunds() {
        Transaction tx = persistDispatchedTransaction();
        persistHeldEscrow(tx);
        Dispute dispute = persistSellerRaisedDispute(tx, DisputeStatus.UNDER_REVIEW);

        Transaction result = escrowEngineService.confirmReceipt(
                tx.getId(), buyer, null, "127.0.0.1");

        // The seller's "buyer won't confirm" grievance is resolved by the
        // confirmation itself — closing it also frees the one-dispute-per-deal
        // slot so the buyer can raise an inspection-window return later.
        Dispute after = disputeRepository.findById(dispute.getId()).orElseThrow();
        assertEquals(DisputeStatus.RESOLVED, after.getStatus(),
                "the seller-raised dispute must be resolved by the buyer's confirmation");
        assertEquals(DisputeOutcome.FAVOUR_SELLER, after.getOutcome(),
                "the dispute closes in the seller's favour (the buyer confirmed)");

        // But the deal only reaches DELIVERED and the money stays held — closing
        // the dispute must NOT release funds.
        assertEquals(TransactionStatus.DELIVERED, result.getStatus(),
                "the transaction must be DELIVERED (inspecting), not COMPLETED");
        EscrowRecord escrow = escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow();
        assertEquals(EscrowStatus.HELD, escrow.getStatus(),
                "closing the dispute at confirm must not release the escrow — funds stay HELD for inspection");
        assertTrue(transactionFeeRepository.findByTransaction(tx).isEmpty(),
                "no fee rows may be written — the deal has not completed");
    }
}