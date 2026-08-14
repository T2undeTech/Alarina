package com.alarina.repository;

import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.ReturnStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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

    // Locked return-collection codes for the admin queue: at or past the wrong
    // attempt ceiling. Terminal statuses (COMPLETED etc.) are filtered in the
    // service so a finished return never appears as "locked". Explicit JOIN FETCH
    // reliably eager-loads transaction + buyer + seller so the controller loop
    // and template never hit LazyInitializationException under open-in-view=false,
    // including on the re-render right after a reset POST.
    @Query("SELECT rr FROM ReturnRequest rr "
            + "JOIN FETCH rr.transaction t "
            + "JOIN FETCH t.buyer "
            + "JOIN FETCH t.seller "
            + "WHERE rr.returnCodeFailedAttempts >= :threshold")
    List<ReturnRequest> findByReturnCodeFailedAttemptsGreaterThanEqual(
            @Param("threshold") int threshold);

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

    /**
     * True if the given transaction has a mandated return (dispute != null) whose
     * status is still in-progress. Used by the auto-release monitor to skip a
     * transaction whose dispute-mandated return has not yet completed, so escrow
     * is not released to the seller before the return resolves. Tx-scoped boolean
     * (no entity fetch) — the per-tx analogue of the system-wide list method above.
     */
    boolean existsByTransactionAndDisputeIsNotNullAndStatusIn(
            com.alarina.model.entity.Transaction transaction, List<ReturnStatus> statuses);

    /**
     * The transaction ids (among those where the user is buyer or seller) that
     * have a return in one of the given statuses — powers the dashboard
     * "Awaiting return" overlay badge (obs 2/3) in a single batch query. The
     * caller passes the in-progress set (REQUESTED/ACCEPTED/IN_TRANSIT), so a
     * COMPLETED/REJECTED return correctly yields no overlay. DISTINCT in case a
     * transaction has had more than one return row; ids only, for per-row
     * membership testing.
     */
    @Query("SELECT DISTINCT r.transaction.id FROM ReturnRequest r "
            + "WHERE (r.transaction.buyer = :user OR r.transaction.seller = :user) "
            + "AND r.status IN :statuses")
    java.util.Set<Long> findTransactionIdsWithReturnInStatus(
            @Param("user") com.alarina.model.entity.User user,
            @Param("statuses") java.util.Collection<ReturnStatus> statuses);

    /**
     * Count of return requests in a given status — feeds the admin statistics
     * returns bar chart (one bar per status).
     */
    long countByStatus(ReturnStatus status);

    /** Count returns across several statuses at once — the "open returns" tile. */
    long countByStatusIn(java.util.Collection<ReturnStatus> statuses);

    /**
     * All return requests, newest first, with the transaction and its buyer/
     * seller eagerly fetched — powers the admin returns oversight table under
     * open-in-view=false (the template reads tx + party names after the
     * transactional boundary closes).
     */
    @EntityGraph(attributePaths = {"transaction", "transaction.buyer", "transaction.seller"})
    List<ReturnRequest> findAllByOrderByCreatedAtDesc();
}