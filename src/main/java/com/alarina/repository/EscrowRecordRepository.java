package com.alarina.repository;

import com.alarina.model.entity.EscrowRecord;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.EscrowStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.util.Optional;

/**
 * Data-access layer for {@link EscrowRecord}.
 *
 * <p>Because the relationship to Transaction is one-directional (escrow
 * owns the FK, transaction does not reference back), service code finds
 * a transaction's escrow record by querying through this repository
 * rather than calling transaction.getEscrowRecord().
 */
@Repository
public interface EscrowRecordRepository extends JpaRepository<EscrowRecord, Long> {

    /** Find the escrow record belonging to a given transaction. */
    Optional<EscrowRecord> findByTransaction(Transaction transaction);

    /** Find the escrow record by the transaction's id directly. */
    Optional<EscrowRecord> findByTransactionId(Long transactionId);

    /**
     * Sum of held money across all escrow records in a given status — the admin
     * statistics "total escrow held" card passes HELD. JPQL SUM returns null
     * when no rows match; the caller coalesces null to zero.
     */
    @Query("SELECT SUM(e.heldAmount) FROM EscrowRecord e WHERE e.status = :status")
    BigDecimal sumHeldAmountByStatus(@Param("status") EscrowStatus status);
}