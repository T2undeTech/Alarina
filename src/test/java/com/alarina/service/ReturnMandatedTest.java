package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.FaultType;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.ReturnShippingMethod;
import com.alarina.model.enums.ReturnStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.DisputeRepository;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.RefundRepository;
import com.alarina.repository.ReturnRequestRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.paystack.PaystackService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-backed integration tests for the MANDATED return — stage 2 of the
 * return batch. A mandated return is one created by a dispute resolved in the
 * buyer's favour with "refund after return": the buyer must ship the item back
 * and the seller confirm receipt before the money moves.
 *
 * <p>This is the contrast to stage 1's voluntary return. Where a voluntary
 * return only flips the escrow record (the known inconsistency), a mandated
 * return does the real reverse-money-movement: on confirm-receipt the
 * transaction flips to REFUNDED, a refund row is recorded, and the escrow flips
 * to REFUNDED. This stage proves that payoff, plus that a mandated return cannot
 * be rejected by the seller (the dispute already decided it).
 *
 * <p>Setup persists the mandated return directly (linked to a dispute, already
 * ACCEPTED, with the return fee marked confirmed) rather than driving it through
 * dispute resolution, which is tested separately. STANDARD_COURIER shipping, so
 * confirm-receipt needs no collection code. The refund is recorded as a row (the
 * real gateway refund is a separate sweep), so no Paystack behaviour is stubbed;
 * PaystackService is a @MockitoBean only so the context can supply it.
 *
 * <p>@SpringBootTest against H2 with @Transactional rollback.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ReturnMandatedTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");
    private static final String ADDR = "12 Return Street, Lagos";
    private static final String PHONE = "+2348000000000";
    private static final String CARRIER = "GIG Logistics";
    private static final String CARRIER_PHONE = "+2348111111111";
    private static final String RETURN_TRACKING = "MANDATEDTRK1";
    private static final String SENDER_PHONE = "+2348122222222";

    @Autowired
    private ReturnService returnService;

    @Autowired
    private TransactionRepository transactionRepository;

    @Autowired
    private EscrowRecordRepository escrowRecordRepository;

    @Autowired
    private ReturnRequestRepository returnRequestRepository;

    @Autowired
    private DisputeRepository disputeRepository;

    @Autowired
    private RefundRepository refundRepository;

    @Autowired
    private UserRepository userRepository;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;

    @BeforeEach
    void setUp() {
        buyer = persistUser("mandated-buyer@example.com", "Mandated Buyer", UserRole.BUYER);
        seller = persistUser("mandated-seller@example.com", "Mandated Seller", UserRole.SELLER);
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

    /** A DISPATCHED transaction (a mandated return leaves the item in the buyer's
     *  hands, so the deal is mid-flight, not COMPLETED). */
    private Transaction persistDispatchedTransaction() {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for mandated-return testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
        tx.setStatus(TransactionStatus.DISPATCHED);
        return transactionRepository.save(tx);
    }

    /** A HELD escrow (a mandated return keeps the escrow HELD until the item is
     *  confirmed back, then flips it to REFUNDED). */
    private EscrowRecord persistHeldEscrow(Transaction tx) {
        EscrowRecord e = new EscrowRecord();
        e.setTransaction(tx);
        e.setHeldAmount(tx.getAgreedAmount());
        e.setStatus(EscrowStatus.HELD);
        return escrowRecordRepository.save(e);
    }

    private Dispute persistResolvedDispute(Transaction tx) {
        Dispute d = new Dispute();
        d.setTransaction(tx);
        d.setRaisedBy(buyer);
        d.setReason("Item not as described");
        d.setStatus(DisputeStatus.RESOLVED);
        d.setOutcome(DisputeOutcome.FAVOUR_BUYER);
        return disputeRepository.save(d);
    }

    /** A mandated return: linked to a dispute, already ACCEPTED, with the return
     *  fee marked confirmed so the ship step is not gated on it. */
    private ReturnRequest persistMandatedReturn(Transaction tx, Dispute dispute) {
        ReturnRequest rr = new ReturnRequest();
        rr.setTransaction(tx);
        rr.setDispute(dispute);
        rr.setReason("Return mandated by dispute " + dispute.getId());
        rr.setFaultType(FaultType.SELLER_FAULT);
        rr.setFeeConfirmedAt(Instant.now());   // fee handshake already settled
        rr.setReturnAddress(ADDR);
        rr.setReturnContactPhone(PHONE);
        rr.setShippingMethod(ReturnShippingMethod.STANDARD_COURIER);
        rr.setStatus(ReturnStatus.ACCEPTED);
        return returnRequestRepository.save(rr);
    }

    // ── The mandated refund payoff ──────────────────────────────────────

    @Test
    @DisplayName("A mandated return, once shipped and confirmed received, refunds the transaction, records a refund, and refunds the escrow")
    void mandatedReturn_shipAndConfirm_refundsTransaction() {
        Transaction tx = persistDispatchedTransaction();
        persistHeldEscrow(tx);
        Dispute d = persistResolvedDispute(tx);
        ReturnRequest rr = persistMandatedReturn(tx, d);

        // Buyer ships it back (fee already confirmed, so the gate passes).
        ReturnRequest shipped = returnService.markShipped(
                rr.getId(), buyer, CARRIER, null, BigDecimal.ZERO, null, RETURN_TRACKING, SENDER_PHONE);
        assertEquals(ReturnStatus.IN_TRANSIT, shipped.getStatus(),
                "the shipped mandated return must be IN_TRANSIT");

        // Seller confirms receipt (STANDARD_COURIER needs no code).
        ReturnRequest completed = returnService.confirmReceived(
                rr.getId(), seller, null, "127.0.0.1");
        assertEquals(ReturnStatus.COMPLETED, completed.getStatus(),
                "the confirmed mandated return must be COMPLETED");

        // The real payoff: transaction reversed, refund recorded, escrow refunded.
        assertEquals(TransactionStatus.REFUNDED,
                transactionRepository.findById(tx.getId()).orElseThrow().getStatus(),
                "a mandated return that completes must reverse the transaction to REFUNDED");
        assertFalse(refundRepository.findByTransaction(tx).isEmpty(),
                "a mandated return that completes must record a refund row");
        assertEquals(EscrowStatus.REFUNDED,
                escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow().getStatus(),
                "a mandated return that completes must refund the escrow");
    }

    // ── A mandated return cannot be rejected ────────────────────────────

    @Test
    @DisplayName("A mandated return cannot be rejected by the seller (the dispute already decided it)")
    void mandatedReturn_cannotBeRejected() {
        Transaction tx = persistDispatchedTransaction();
        persistHeldEscrow(tx);
        Dispute d = persistResolvedDispute(tx);
        // A mandated return sitting at REQUESTED (before the seller provides an address).
        ReturnRequest rr = new ReturnRequest();
        rr.setTransaction(tx);
        rr.setDispute(d);
        rr.setReason("Return mandated by dispute " + d.getId());
        rr.setStatus(ReturnStatus.REQUESTED);
        returnRequestRepository.save(rr);

        assertThrows(InvalidStateException.class,
                () -> returnService.rejectReturn(rr.getId(), seller, "don't want it back"),
                "a dispute-mandated return cannot be rejected");
    }
}