package com.alarina.repository;

import com.alarina.model.entity.CancellationRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.CancellationDecision;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence for {@link CancellationRequest}. The service guarantees at
 * most one PENDING request per transaction, so the "find pending" lookup
 * is single-result.
 */
public interface CancellationRequestRepository
        extends JpaRepository<CancellationRequest, Long> {

    /**
     * The current PENDING request for a transaction, if any, with the
     * requester eagerly loaded so the detail page can render "X requested
     * cancellation" outside the session (open-in-view is disabled).
     */
    @EntityGraph(attributePaths = "requester")
    Optional<CancellationRequest> findFirstByTransactionAndDecisionOrderByRequestedAtDesc(
            Transaction transaction, CancellationDecision decision);

    /**
     * The requester's most recent request on a transaction (any decision), used
     * to surface a declined outcome on their detail page after it's no longer
     * pending.
     */
    @EntityGraph(attributePaths = "requester")
    Optional<CancellationRequest> findFirstByTransactionAndRequesterOrderByRequestedAtDesc(
            Transaction transaction, com.alarina.model.entity.User requester);

    /** Whether a request in the given decision state exists for the transaction. */
    boolean existsByTransactionAndDecision(Transaction transaction, CancellationDecision decision);

    /** Whether this requester has already raised a request on this transaction (their one slot). */
    boolean existsByTransactionIdAndRequesterId(Long transactionId, Long requesterId);

    /** All requests in a given decision state — the auto-decline monitor scans PENDING. */
    List<CancellationRequest> findByDecision(CancellationDecision decision);
}