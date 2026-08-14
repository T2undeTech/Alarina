package com.alarina.repository;

import com.alarina.model.entity.Refund;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.RefundStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link Refund}.
 */
@Repository
public interface RefundRepository extends JpaRepository<Refund, Long> {

    /** All refunds issued for a transaction. */
    List<Refund> findByTransaction(Transaction transaction);

    /** Look up a refund by Paystack's reference. */
    Optional<Refund> findByGatewayReference(String gatewayReference);

    /** All refunds currently in a given status. */
    List<Refund> findByStatus(RefundStatus status);

    /**
     * Row-locked lookup by the ORIGIN-CHARGE reference, for the refund webhook.
     * gatewayReference holds the charge reference a refund is issued against (the
     * match-key ruling), and the refund webhook is matched by its
     * transaction_reference against exactly that - NOT by any refund-specific
     * identifier. PESSIMISTIC_WRITE so a duplicate/retried webhook for the same
     * charge serialises behind the first and settles exactly once. Mirrors the
     * payout webhook's findByGatewayTransferReferenceForUpdate.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from Refund r where r.gatewayReference = :reference")
    Optional<Refund> findByGatewayReferenceForUpdate(@Param("reference") String reference);

    /**
     * Claimed-but-unconfirmed refunds (INITIATING) whose claim was taken before
     * the given cutoff — i.e. stranded long enough to be treated as stale. The
     * stale-claim reconciler reads these and checks each against Paystack's List
     * Refunds, AMOUNT-CHECKED: adopt an amount-matching refund (-> PROCESSING),
     * escalate an amount-divergent one (-> NEEDS_MANUAL), or revert to PENDING if
     * none exists.
     */
    List<Refund> findByStatusAndUpdatedAtBefore(RefundStatus status, Instant cutoff);
}