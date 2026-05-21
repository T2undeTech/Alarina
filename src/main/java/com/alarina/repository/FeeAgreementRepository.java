package com.alarina.repository;

import com.alarina.model.entity.FeeAgreement;
import com.alarina.model.entity.Transaction;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Data-access layer for {@link FeeAgreement}.
 */
@Repository
public interface FeeAgreementRepository extends JpaRepository<FeeAgreement, Long> {

    /** Fetch the single fee agreement for a transaction. */
    @EntityGraph(attributePaths = {"transaction"})
    Optional<FeeAgreement> findByTransaction(Transaction transaction);

    /** Same lookup by tx id — useful when you don't have the Transaction object on hand. */
    @EntityGraph(attributePaths = {"transaction"})
    Optional<FeeAgreement> findByTransactionId(Long transactionId);

    /** Existence check — used in createFeeAgreement to enforce one-per-tx. */
    boolean existsByTransaction(Transaction transaction);
}