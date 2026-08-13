package com.alarina.repository;

import com.alarina.model.entity.Payout;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.PayoutStatus;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PayoutRepository extends JpaRepository<Payout, Long> {

    /** Plain lookup by transfer reference (display / existence checks). */
    Optional<Payout> findByGatewayTransferReference(String gatewayTransferReference);

    /**
     * Row-locked lookup by transfer reference for the transfer webhook, mirroring
     * the funding side's findByGatewayReferenceForUpdate. PESSIMISTIC_WRITE
     * serializes any duplicate/retried transfer webhook so the payout-confirm
     * reconciles exactly once.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payout p where p.gatewayTransferReference = :ref")
    Optional<Payout> findByGatewayTransferReferenceForUpdate(@Param("ref") String ref);

    /** All payouts for a transaction (a completion creates exactly one; guards re-entry). */
    List<Payout> findByTransaction(Transaction transaction);

    /**
     * Payouts parked awaiting the seller's bank setup - swept and released when
     * the seller adds a recipient code (the no-recipient hold-and-release edge).
     */
    List<Payout> findByStatus(PayoutStatus status);
}