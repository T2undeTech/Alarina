package com.alarina.repository;

import com.alarina.model.entity.Payment;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.PaymentStatus;
import org.springframework.data.jpa.repository.JpaRepository;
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

    /** All payments currently in a given status. */
    List<Payment> findByStatus(PaymentStatus status);
}