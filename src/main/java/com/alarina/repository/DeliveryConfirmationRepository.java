package com.alarina.repository;

import com.alarina.model.entity.DeliveryConfirmation;
import com.alarina.model.entity.Transaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Data-access layer for {@link DeliveryConfirmation}.
 */
@Repository
public interface DeliveryConfirmationRepository extends JpaRepository<DeliveryConfirmation, Long> {

    /** The confirmation record for a transaction. */
    Optional<DeliveryConfirmation> findByTransaction(Transaction transaction);

    /** The confirmation record by the transaction's id directly. */
    Optional<DeliveryConfirmation> findByTransactionId(Long transactionId);
}