package com.alarina.repository;

import com.alarina.model.entity.Payment;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.PaymentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link Payment}.
 */
@Repository
public interface PaymentRepository extends JpaRepository<Payment, Long> {

    /** All payment attempts for a transaction (could be more than one). */
    List<Payment> findByTransaction(Transaction transaction);

    /** Look up a payment by Paystack's reference — used in webhook handling. */
    Optional<Payment> findByGatewayReference(String gatewayReference);

    /**
     * Look up a payment by reference UNDER A PESSIMISTIC WRITE LOCK, for the
     * confirmPayment funnel. The webhook and the callback fire near-simultaneously
     * (Paystack sends both), so a plain check-then-act on the PENDING status would
     * let both create an EscrowRecord (double escrow). This lock serializes the two
     * at the row: the first caller holds it for the duration of its transaction;
     * the second blocks, then re-reads the now-SUCCESSFUL row and no-ops. Use this
     * ONLY on the mutating confirm path; non-mutating reads use the plain lookup.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM Payment p WHERE p.gatewayReference = :reference")
    Optional<Payment> findByGatewayReferenceForUpdate(@Param("reference") String reference);

    /** All payments currently in a given status. */
    List<Payment> findByStatus(PaymentStatus status);

    /**
     * The SUCCESSFUL funding payment for a transaction, if any — the origin charge
     * a refund is issued against (RefundService.recordRefundFor reads its
     * gatewayReference for the ALARINA-... allowlist). findFirst because, although
     * a transaction can have several payment attempts (failed/abandoned retries),
     * the funding flow lands at most one SUCCESSFUL row; ordering by id keeps the
     * result deterministic if that ever changes.
     */
    Optional<Payment> findFirstByTransactionIdAndStatusOrderByIdAsc(
            Long transactionId, PaymentStatus status);

    /**
     * The SUCCESSFUL payment of a specific PURPOSE for a transaction, if any.
     * The purpose-scoped successor to the lookup above: once a transaction can
     * carry a second SUCCESSFUL charge (the seller's SELLER_PLATFORM_FEE), a refund must
     * be issued against the FUNDING charge only — never the fee charge (whose
     * ALARINA-SELLERFEE- reference would otherwise pass the refund allowlist and
     * a full buyer refund could be POSTed against the small fee). recordRefundFor
     * uses this with PaymentPurpose.FUNDING. A one-time backfill sets legacy rows
     * to FUNDING, so this cleanly matches purpose = FUNDING with no null case.
     */
    Optional<Payment> findFirstByTransactionIdAndPurposeAndStatusOrderByIdAsc(
            Long transactionId, com.alarina.model.enums.PaymentPurpose purpose,
            PaymentStatus status);

    /**
     * Whether a transaction has a payment of a given purpose in a given status.
     * hasConfirmedSellerPlatformFee(tx) uses this with (SELLER_PLATFORM_FEE, SUCCESSFUL) as the
     * single source of truth for "the seller has paid the platform fee" — read by
     * the platform-fee initiate gate, the confirmDispatch gate, the completion
     * discriminator, and the seller UI, so those four can never drift apart.
     */
    boolean existsByTransactionAndPurposeAndStatus(
            Transaction transaction, com.alarina.model.enums.PaymentPurpose purpose,
            PaymentStatus status);
}