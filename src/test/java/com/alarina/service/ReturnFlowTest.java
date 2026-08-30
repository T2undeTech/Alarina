package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.ReturnShippingMethod;
import com.alarina.model.enums.ReturnStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.RefundRepository;
import com.alarina.repository.ReturnRequestRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.paystack.PaystackService;
import java.math.BigDecimal;
import java.math.RoundingMode;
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

/**
 * Database-backed integration tests for the core return lifecycle in
 * ReturnService — stage 1 of the return batch.
 *
 * <p>Covers the VOLUNTARY return happy path end to end, driven through real
 * service calls: the buyer raises a return on a completed deal, the seller
 * accepts it, the buyer ships it back, and the seller confirms receipt. Plus
 * the state and party guards on each of those four steps, and rejection.
 *
 * <p>All returns here use STANDARD_COURIER shipping (so confirm-receipt needs no
 * collection code) and are voluntary (no linked dispute, so faultType is null —
 * which means the seller owes no return fee and the fee-handshake gate is
 * skipped). This keeps stage 1 to the clean core flow; the fee-handshake, admin
 * actions, and the report/escalation paths are separate, deferred work.
 *
 * <p>KNOWN INCONSISTENCY asserted as-is: when a voluntary return completes, only
 * the escrow record flips to REFUNDED — the transaction stays COMPLETED and no
 * refund row is created (no money actually moves back). This is a registered bug
 * awaiting its own fix; the test pins the current behaviour honestly rather than
 * the desired behaviour. The mandated-return refund payoff is stage 2.
 *
 * <p>Returns start from a COMPLETED transaction whose escrow was RELEASED in the
 * forward flow. @SpringBootTest against H2 with @Transactional rollback;
 * PaystackService is a @MockitoBean only so the context can supply the bean.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ReturnFlowTest {

    private static final BigDecimal AGREED = new BigDecimal("20000.00");
    private static final String ADDR = "12 Return Street, Lagos";
    private static final String PHONE = "+2348000000000";
    private static final String CARRIER = "GIG Logistics";
    private static final String CARRIER_PHONE = "+2348111111111";
    private static final String RETURN_TRACKING = "RETURNTRACK01";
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
    private RefundRepository refundRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private TrackingNumberService trackingNumberService;

    @MockitoBean
    private PaystackService paystackService;

    private User buyer;
    private User seller;
    private User stranger;

    @BeforeEach
    void setUp() {
        buyer = persistUser("return-buyer@example.com", "Return Buyer", UserRole.BUYER);
        seller = persistUser("return-seller@example.com", "Return Seller", UserRole.SELLER);
        stranger = persistUser("return-stranger@example.com", "Return Stranger", UserRole.BUYER);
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

    /** A COMPLETED transaction (returns start from here). */
    private Transaction persistCompletedTransaction() {
        Transaction tx = new Transaction();
        tx.setBuyer(buyer);
        tx.setSeller(seller);
        tx.setItemTitle("Test item");
        tx.setItemDescription("An item used only for return-flow testing.");
        tx.setAgreedAmount(AGREED);
        tx.setEscrowFee(AGREED.multiply(new BigDecimal("0.02")).setScale(2, RoundingMode.HALF_EVEN));
        tx.setDeliveryMode(DeliveryMode.STANDARD_COURIER);
        tx.setBuyerDispatchConsented(false);
        tx.setSellerDispatchConsented(false);
        tx.setDeliveryDeadline(LocalDate.now().plusDays(7));
        tx.setStatus(TransactionStatus.COMPLETED);
        return transactionRepository.save(tx);
    }

    /** A RELEASED escrow (the forward flow released it; a return flips it back). */
    private EscrowRecord persistReleasedEscrow(Transaction tx) {
        EscrowRecord e = new EscrowRecord();
        e.setTransaction(tx);
        e.setHeldAmount(tx.getAgreedAmount());
        e.setStatus(EscrowStatus.RELEASED);
        return escrowRecordRepository.save(e);
    }


    // ── The voluntary return, end to end ────────────────────────────────

    @Test
    @DisplayName("A voluntary return runs end to end: request, accept, ship, confirm — return COMPLETED, escrow REFUNDED, but the transaction stays COMPLETED with no refund row (the known inconsistency)")
    void voluntaryReturn_endToEnd_completesButLeavesTransactionUnrefunded() {
        Transaction tx = persistCompletedTransaction();
        persistReleasedEscrow(tx);

        // 1. Buyer raises the return.
        ReturnRequest raised = returnService.raiseReturnRequest(tx.getId(), buyer, "Changed my mind");
        assertEquals(ReturnStatus.REQUESTED, raised.getStatus(),
                "a newly raised return must be REQUESTED");

        // 2. Seller accepts (address, phone, shipping method).
        ReturnRequest accepted = returnService.acceptReturn(
                raised.getId(), seller, ADDR, PHONE, ReturnShippingMethod.STANDARD_COURIER);
        assertEquals(ReturnStatus.ACCEPTED, accepted.getStatus(),
                "an accepted return must be ACCEPTED");

        // 3. Buyer ships it back (carrier details; no fee gate on a voluntary return).
        ReturnRequest shipped = returnService.markShipped(
                raised.getId(), buyer, CARRIER, null, BigDecimal.ZERO, null, RETURN_TRACKING, SENDER_PHONE);
        assertEquals(ReturnStatus.IN_TRANSIT, shipped.getStatus(),
                "a shipped return must be IN_TRANSIT");

        // 4. Seller confirms receipt (STANDARD_COURIER needs no collection code).
        ReturnRequest completed = returnService.confirmReceived(
                raised.getId(), seller, null, "127.0.0.1");
        assertEquals(ReturnStatus.COMPLETED, completed.getStatus(),
                "a confirmed return must be COMPLETED");

        // The escrow flips to REFUNDED...
        assertEquals(EscrowStatus.REFUNDED,
                escrowRecordRepository.findByTransactionId(tx.getId()).orElseThrow().getStatus(),
                "completing the return flips the escrow to REFUNDED");
        // ...but the transaction stays COMPLETED and NO refund row exists — the
        // known voluntary-return inconsistency, asserted as-is.
        assertEquals(TransactionStatus.COMPLETED,
                transactionRepository.findById(tx.getId()).orElseThrow().getStatus(),
                "a VOLUNTARY return leaves the transaction COMPLETED (the known inconsistency)");
        assertTrue(refundRepository.findByTransaction(tx).isEmpty(),
                "a VOLUNTARY return records NO refund row (the known inconsistency)");
    }

    // ── raiseReturnRequest guards ───────────────────────────────────────

    @Test
    @DisplayName("A non-buyer cannot raise a return")
    void raise_byNonBuyer_throwsAccessDenied() {
        Transaction tx = persistCompletedTransaction();
        persistReleasedEscrow(tx);
        assertThrows(AccessDeniedException.class,
                () -> returnService.raiseReturnRequest(tx.getId(), seller, "no"),
                "only the buyer may raise a return");
    }

    @Test
    @DisplayName("A return cannot be raised on a non-COMPLETED transaction")
    void raise_fromNonCompleted_throwsInvalidState() {
        Transaction tx = persistCompletedTransaction();
        tx.setStatus(TransactionStatus.PAID);
        transactionRepository.save(tx);
        persistReleasedEscrow(tx);
        assertThrows(InvalidStateException.class,
                () -> returnService.raiseReturnRequest(tx.getId(), buyer, "too early"),
                "a return can only be raised on a COMPLETED transaction");
    }

    @Test
    @DisplayName("A second return cannot be raised while one is already active")
    void raise_withExistingActiveReturn_throwsInvalidState() {
        Transaction tx = persistCompletedTransaction();
        persistReleasedEscrow(tx);
        returnService.raiseReturnRequest(tx.getId(), buyer, "first");
        assertThrows(InvalidStateException.class,
                () -> returnService.raiseReturnRequest(tx.getId(), buyer, "second"),
                "a transaction may not have two active returns");
    }

    // ── acceptReturn guards ─────────────────────────────────────────────

    @Test
    @DisplayName("A non-seller cannot accept a return")
    void accept_byNonSeller_throwsAccessDenied() {
        ReturnRequest rr = raiseFor(persistWithEscrow());
        assertThrows(AccessDeniedException.class,
                () -> returnService.acceptReturn(
                        rr.getId(), buyer, ADDR, PHONE, ReturnShippingMethod.STANDARD_COURIER),
                "only the seller may accept a return");
    }

    @Test
    @DisplayName("Accepting a return with no return address is refused")
    void accept_missingAddress_throwsValidation() {
        ReturnRequest rr = raiseFor(persistWithEscrow());
        assertThrows(EntityValidationException.class,
                () -> returnService.acceptReturn(
                        rr.getId(), seller, null, PHONE, ReturnShippingMethod.STANDARD_COURIER),
                "a return address is required to accept a return");
    }

    // ── rejectReturn guards ─────────────────────────────────────────────

    @Test
    @DisplayName("Rejecting a REQUESTED voluntary return moves it to REJECTED")
    void reject_fromRequested_succeeds() {
        ReturnRequest rr = raiseFor(persistWithEscrow());
        ReturnRequest rejected = returnService.rejectReturn(rr.getId(), seller, "Not accepting returns");
        assertEquals(ReturnStatus.REJECTED, rejected.getStatus(),
                "a rejected return must be REJECTED");
    }

    @Test
    @DisplayName("A non-seller cannot reject a return")
    void reject_byNonSeller_throwsAccessDenied() {
        ReturnRequest rr = raiseFor(persistWithEscrow());
        assertThrows(AccessDeniedException.class,
                () -> returnService.rejectReturn(rr.getId(), buyer, "no"),
                "only the seller may reject a return");
    }

    // ── markShipped guards ──────────────────────────────────────────────

    @Test
    @DisplayName("A non-buyer cannot mark a return shipped")
    void markShipped_byNonBuyer_throwsAccessDenied() {
        ReturnRequest rr = acceptFor(raiseFor(persistWithEscrow()));
        assertThrows(AccessDeniedException.class,
                () -> returnService.markShipped(
                        rr.getId(), seller, CARRIER, CARRIER_PHONE, BigDecimal.ZERO, null, null, null),
                "only the buyer may mark a return shipped");
    }

    @Test
    @DisplayName("Marking shipped from a non-ACCEPTED state is refused")
    void markShipped_fromRequested_throwsInvalidState() {
        ReturnRequest rr = raiseFor(persistWithEscrow());   // still REQUESTED, not ACCEPTED
        assertThrows(InvalidStateException.class,
                () -> returnService.markShipped(
                        rr.getId(), buyer, CARRIER, CARRIER_PHONE, BigDecimal.ZERO, null, null, null),
                "a return can only be marked shipped from ACCEPTED");
    }

    @Test
    @DisplayName("Marking shipped with no carrier details is refused")
    void markShipped_missingCarrier_throwsValidation() {
        ReturnRequest rr = acceptFor(raiseFor(persistWithEscrow()));
        assertThrows(EntityValidationException.class,
                () -> returnService.markShipped(
                        rr.getId(), buyer, null, null, BigDecimal.ZERO, null, null, null),
                "carrier name is required to mark a return shipped");
    }

    // ── confirmReceived guards ──────────────────────────────────────────

    @Test
    @DisplayName("A non-seller cannot confirm return receipt")
    void confirmReceived_byNonSeller_throwsAccessDenied() {
        ReturnRequest rr = shipFor(acceptFor(raiseFor(persistWithEscrow())));
        assertThrows(AccessDeniedException.class,
                () -> returnService.confirmReceived(rr.getId(), buyer, null, "127.0.0.1"),
                "only the seller may confirm return receipt");
    }

    @Test
    @DisplayName("Confirming receipt from a non-IN_TRANSIT state is refused")
    void confirmReceived_fromAccepted_throwsInvalidState() {
        ReturnRequest rr = acceptFor(raiseFor(persistWithEscrow()));   // ACCEPTED, not IN_TRANSIT
        assertThrows(InvalidStateException.class,
                () -> returnService.confirmReceived(rr.getId(), seller, null, "127.0.0.1"),
                "a return can only be confirmed received from IN_TRANSIT");
    }

    // ── Return tracking-number uniqueness + validation ──────────────────

    @Test
    @DisplayName("A brand-new return (no logistics id yet) with a tracking number already used on another return is refused")
    void shipReturn_duplicateTrackingOnNewRecord_rejected() {
        // Return A ships with the number.
        ReturnRequest a = acceptFor(raiseFor(persistWithEscrow()));
        returnService.markShipped(
                a.getId(), buyer, CARRIER, null, BigDecimal.ZERO, null, "DUPTRACK001", SENDER_PHONE);

        // Return B is a different return whose logistics row does not exist yet
        // (null id on first shipment). It must still be caught as a duplicate.
        // isTakenAnywhere uses a plain exists check when the id is null; note
        // Spring Data would anyway rewrite a null-arg IdNot to "id IS NOT NULL",
        // so both forms catch a saved duplicate — the plain check is kept as
        // explicit, self-documenting code, not because a null id could slip.
        ReturnRequest b = acceptFor(raiseFor(persistWithEscrow()));
        assertThrows(EntityValidationException.class,
                () -> returnService.markShipped(
                        b.getId(), buyer, CARRIER, null, BigDecimal.ZERO, null, "DUPTRACK001", SENDER_PHONE),
                "a first-time return shipment must not slip a duplicate tracking number past the check");
    }

    @Test
    @DisplayName("A return cannot reuse a tracking number already on a forward transaction (cross-pool)")
    void shipReturn_trackingUsedOnForwardTransaction_rejected() {
        // A forward transaction already carries this number.
        Transaction forward = persistCompletedTransaction();
        forward.setTrackingNumber("XPOOL00001");
        transactionRepository.save(forward);

        // A return trying to ship with the same number is refused — uniqueness
        // spans both pools.
        ReturnRequest rr = acceptFor(raiseFor(persistWithEscrow()));
        assertThrows(EntityValidationException.class,
                () -> returnService.markShipped(
                        rr.getId(), buyer, CARRIER, null, BigDecimal.ZERO, null, "XPOOL00001", SENDER_PHONE),
                "a return may not reuse a forward transaction's tracking number");
    }

    @Test
    @DisplayName("A forward dispatch cannot reuse a tracking number already on a return (cross-pool, reverse)")
    void forwardDispatch_trackingUsedOnReturn_seenAsTaken() {
        // A return ships with this number (stored in return_logistics).
        ReturnRequest rr = acceptFor(raiseFor(persistWithEscrow()));
        returnService.markShipped(
                rr.getId(), buyer, CARRIER, null, BigDecimal.ZERO, null, "XPOOL00002", SENDER_PHONE);

        // From the forward side, the number is seen as taken: isTakenAnywhere
        // (excluding some other transaction id) reports true because it queries
        // the return pool too. This is the cross-pool check the forward dispatch
        // relies on.
        assertTrue(
                trackingNumberService.isTakenAnywhere("XPOOL00002", 999999L, null),
                "a return's tracking number must block a forward dispatch reusing it");
    }

    @Test
    @DisplayName("A Local Dispatch return ships with the rider's phone and no tracking number")
    void shipReturn_localDispatch_ridersPhoneNoTracking_succeeds() {
        // Local Dispatch returns use the rider's (carrier's) phone and a
        // collection code — no sender phone, no tracking number required.
        ReturnRequest rr = acceptForLocalDispatch(raiseFor(persistWithEscrow()));
        ReturnRequest shipped = returnService.markShipped(
                rr.getId(), buyer, CARRIER, CARRIER_PHONE, BigDecimal.ZERO, "ABC-123-XY", null, null);
        assertEquals(ReturnStatus.IN_TRANSIT, shipped.getStatus(),
                "a Local Dispatch return ships on carrier name + phone, without tracking");
    }

    @Test
    @DisplayName("A Standard Courier return with a malformed tracking number is refused")
    void shipReturn_malformedTracking_rejected() {
        // Too short for the 10-20 gate — the shared service's format rule applies
        // on the return side exactly as on the forward side.
        ReturnRequest rr = acceptFor(raiseFor(persistWithEscrow()));
        assertThrows(EntityValidationException.class,
                () -> returnService.markShipped(
                        rr.getId(), buyer, CARRIER, null, BigDecimal.ZERO, null, "SHORT", SENDER_PHONE),
                "a return tracking number shorter than 10 characters is refused");
    }

    // ── small helpers to reach a given step ─────────────────────────────

    private Transaction persistWithEscrow() {
        Transaction tx = persistCompletedTransaction();
        persistReleasedEscrow(tx);
        return tx;
    }

    private ReturnRequest raiseFor(Transaction tx) {
        return returnService.raiseReturnRequest(tx.getId(), buyer, "Changed my mind");
    }

    private ReturnRequest acceptFor(ReturnRequest rr) {
        return returnService.acceptReturn(
                rr.getId(), seller, ADDR, PHONE, ReturnShippingMethod.STANDARD_COURIER);
    }

    private ReturnRequest shipFor(ReturnRequest rr) {
        return returnService.markShipped(
                rr.getId(), buyer, CARRIER, null, BigDecimal.ZERO, null, RETURN_TRACKING, SENDER_PHONE);
    }

    private ReturnRequest acceptForLocalDispatch(ReturnRequest rr) {
        return returnService.acceptReturn(
                rr.getId(), seller, ADDR, PHONE, ReturnShippingMethod.LOCAL_DISPATCH);
    }
}