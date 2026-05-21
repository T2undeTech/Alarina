package com.alarina.repository;

import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DisputeStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.EntityGraph;
import java.util.Optional;

import java.util.List;

/**
 * Data-access layer for {@link Dispute}.
 */
@Repository
public interface DisputeRepository extends JpaRepository<Dispute, Long> {

    /** All disputes raised against a transaction. */
    List<Dispute> findByTransaction(Transaction transaction);

    /**
     * Eagerly fetch transaction (with its buyer and seller) and the two
     * User relationships that the controller's toView dereferences.
     * Prevents LazyInitializationException after the @Transactional
     * service method returns (open-in-view is disabled).
     */
    @Override
    @EntityGraph(attributePaths = {
            "transaction",
            "transaction.buyer",
            "transaction.seller",
            "raisedBy",
            "resolvedBy"
    })
    Optional<Dispute> findById(Long id);

    /** All disputes opened by a given user. */
    List<Dispute> findByRaisedBy(User raisedBy);

    /** All disputes in a given status — used by the admin queue. */
    List<Dispute> findByStatus(DisputeStatus status);
}