package com.alarina.repository;

import com.alarina.model.entity.ManualDelivery;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.LogisticsStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link ManualDelivery}.
 */
@Repository
public interface ManualDeliveryRepository extends JpaRepository<ManualDelivery, Long> {

    /** The manual delivery record for a transaction. */
    Optional<ManualDelivery> findByTransaction(Transaction transaction);

    /** The manual delivery record by the transaction's id directly. */
    Optional<ManualDelivery> findByTransactionId(Long transactionId);

    /** All manual deliveries in a given status. */
    List<ManualDelivery> findByStatus(LogisticsStatus status);
}