package com.alarina.repository;

import com.alarina.model.entity.DeliveryConfirmation;
import com.alarina.model.entity.Transaction;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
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

    // Locked forward-delivery codes for the admin queue: at or past the wrong
    // attempt ceiling and not yet confirmed (a confirmed one is moot). Explicit
    // JOIN FETCH (not @EntityGraph) reliably eager-loads transaction + buyer +
    // seller in the query SQL, so the controller loop and template's nested
    // field access never hit LazyInitializationException under open-in-view=false
    // - including on the re-render right after a reset POST.
    @org.springframework.data.jpa.repository.Query(
            "SELECT dc FROM DeliveryConfirmation dc "
                    + "JOIN FETCH dc.transaction t "
                    + "JOIN FETCH t.buyer "
                    + "JOIN FETCH t.seller "
                    + "WHERE dc.failedAttempts >= :threshold AND dc.confirmed = false")
    List<DeliveryConfirmation> findByFailedAttemptsGreaterThanEqualAndConfirmedFalse(
            @org.springframework.data.repository.query.Param("threshold") int threshold);
}