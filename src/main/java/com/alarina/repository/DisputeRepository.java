package com.alarina.repository;

import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DisputeStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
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
     * Count of disputes whose status is in the given set — the single source
     * for the admin "open disputes" number, used by the statistics page. The
     * caller passes the open set (OPEN, UNDER_REVIEW, DEFERRED). Derived count
     * query: same status filter as the disputes-queue split, but returns a
     * number instead of loading rows.
     */
    long countByStatusIn(java.util.Collection<DisputeStatus> statuses);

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

    /**
     * All disputes, newest first, with the transaction (and its buyer and
     * seller) plus the raiser and resolver eagerly loaded — powers the admin
     * dispute queue. The @EntityGraph mirrors findById so the list and the
     * detail page can read these associations under open-in-view=false.
     */
    @EntityGraph(attributePaths = {
            "transaction",
            "transaction.buyer",
            "transaction.seller",
            "raisedBy",
            "resolvedBy"
    })
    List<Dispute> findAllByOrderByCreatedAtDesc();

    /**
     * The most recent dispute on a transaction, eagerly loaded. Powers the
     * dispute card on the buyer/seller transaction-detail page and the
     * decision to suppress confirm-receipt while a dispute is active. The
     * @EntityGraph mirrors findById so the lazy associations are safe to
     * read in the template under open-in-view=false.
     */
    @EntityGraph(attributePaths = {
            "transaction",
            "transaction.buyer",
            "transaction.seller",
            "raisedBy",
            "resolvedBy"
    })
    Optional<Dispute> findFirstByTransactionOrderByCreatedAtDesc(Transaction transaction);

    /**
     * The active (OPEN or UNDER_REVIEW) dispute on a transaction, if any,
     * eagerly loaded. Lets the escrow engine see who raised it (to decide
     * whether the buyer may confirm receipt) and keeps the auto-release
     * monitor off disputed transactions.
     */
    @EntityGraph(attributePaths = {
            "transaction",
            "transaction.buyer",
            "transaction.seller",
            "raisedBy",
            "resolvedBy"
    })
    Optional<Dispute> findFirstByTransactionAndStatusInOrderByCreatedAtDesc(
            Transaction transaction, java.util.Collection<DisputeStatus> statuses);

    /**
     * Candidates for the obs-19 response-window nudge: active disputes whose
     * counterparty hasn't responded and which haven't been nudged yet. The
     * scheduled monitor applies the midpoint-time test in Java (it's computed
     * off responseDeadline with a half-window offset). The entity graph eagerly
     * loads the transaction (and its buyer/seller) plus raisedBy so the monitor
     * can derive the counterparty and build the notification under
     * open-in-view=false, mirroring the other finders here.
     */
    @EntityGraph(attributePaths = {
            "transaction",
            "transaction.buyer",
            "transaction.seller",
            "raisedBy",
            "resolvedBy"
    })
    List<Dispute> findByStatusInAndCounterpartyRespondedAtIsNullAndNudgeSentAtIsNull(
            java.util.Collection<DisputeStatus> statuses);

    /**
     * The transaction ids (among those where the user is buyer or seller) that
     * have a dispute in one of the given statuses — powers the dashboard
     * "Disputed" overlay badge (obs 2/3) in a single batch query, avoiding an
     * N+1 over the row list. DISTINCT because a transaction may have had several
     * disputes over time; the status filter means only an active one (passed
     * ACTIVE_DISPUTE_STATUSES by the caller) qualifies — "disputed now", not
     * "ever disputed". Returns ids only (no entity graph needed): the caller
     * just tests membership per row.
     */
    @Query("SELECT DISTINCT d.transaction.id FROM Dispute d "
            + "WHERE (d.transaction.buyer = :user OR d.transaction.seller = :user) "
            + "AND d.status IN :statuses")
    java.util.Set<Long> findTransactionIdsWithDisputeInStatus(
            @Param("user") User user,
            @Param("statuses") java.util.Collection<DisputeStatus> statuses);
}