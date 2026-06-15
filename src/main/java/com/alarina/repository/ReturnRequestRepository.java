package com.alarina.repository;

import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.ReturnStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.EntityGraph;

import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link ReturnRequest}.
 */
@Repository
public interface ReturnRequestRepository extends JpaRepository<ReturnRequest, Long> {

    /**
     * Override findById to eagerly fetch the transaction and its buyer/seller
     * — controllers' toView methods access nested fields on these relationships,
     * which would otherwise fail with LazyInitializationException because
     * spring.jpa.open-in-view=false closes the session before the controller
     * runs.
     */
    @Override
    @EntityGraph(attributePaths = {"transaction", "transaction.buyer", "transaction.seller"})
    Optional<ReturnRequest> findById(Long id);

    /** The return request(s) for a transaction. */
    List<ReturnRequest> findByTransaction(Transaction transaction);

    /** All return requests in a given status. */
    List<ReturnRequest> findByStatus(ReturnStatus status);

    /**
     * Whether any return already holds this collection code — the global
     * uniqueness check for the Local Dispatch return collection code (Section
     * 4.3), mirroring the forward generator's existsBy uniqueness loop.
     */
    boolean existsByReturnCollectionCode(String returnCollectionCode);

    /**
     * Dispute-mandated returns (dispute FK set) currently in any of the given
     * states — feeds the stale-mandated-return monitor (Section 4.2 Stage 1b),
     * which watches the live states for stalls that block a buyer's refund.
     */
    List<ReturnRequest> findByDisputeIsNotNullAndStatusIn(List<ReturnStatus> statuses);
}