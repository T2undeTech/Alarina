package com.alarina.repository;

import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.TransactionFee;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Data-access layer for {@link TransactionFee}.
 */
@Repository
public interface TransactionFeeRepository extends JpaRepository<TransactionFee, Long> {

    /** Both fee rows (buyer share + seller share) for a transaction. */
    List<TransactionFee> findByTransaction(Transaction transaction);

    /** All unpaid fee rows — used to compute a user's soft-block status. */
    List<TransactionFee> findByPaidFalse();

    /**
     * Whether a fee row for a given payer exists on a transaction. Used by
     * TransactionFeeService.hasPaidSellerFeeRow for the completion-time
     * platform-fee invariant check (a SUCCESSFUL SELLER_PLATFORM_FEE payment must
     * coexist with a SELLER fee row, both written in one transaction).
     */
    boolean existsByTransactionAndPayer(
            Transaction transaction, com.alarina.model.enums.FeePayer payer);
}