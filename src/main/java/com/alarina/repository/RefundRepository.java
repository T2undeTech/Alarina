package com.alarina.repository;

import com.alarina.model.entity.Refund;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.RefundStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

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
}