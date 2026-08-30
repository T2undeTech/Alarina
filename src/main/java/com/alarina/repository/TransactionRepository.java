package com.alarina.repository;

import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.TransactionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.EntityGraph;


import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link Transaction}.
 *
 * <p>The derived queries below let the service layer fetch a user's
 * transactions (as buyer or seller) and find transactions by status —
 * the latter is used by the scheduled monitor that auto-completes
 * transactions whose inspection window has expired.
 */
@Repository
public interface TransactionRepository extends JpaRepository<Transaction, Long> {

    /**
     * True if some OTHER transaction (a different id) already carries this exact
     * tracking number. Used to keep courier tracking numbers unique across
     * transactions: a seller cannot reuse a number already linked to another
     * deal. The id-exclusion means re-confirming dispatch on the SAME
     * transaction with its own number does not count as a clash.
     */
    boolean existsByTrackingNumberAndIdNot(String trackingNumber, Long id);

    /**
     * True if ANY transaction carries this tracking number (no exclusion). Used
     * by TrackingNumberService when checking a return's number against the
     * forward pool, where no transaction is being excluded.
     */
    boolean existsByTrackingNumber(String trackingNumber);

    /** All transactions where the given user is the buyer. */
    List<Transaction> findByBuyer(User buyer);

    /** All transactions where the given user is the seller. */
    List<Transaction> findBySeller(User seller);

    /** All transactions currently in a given status. */
    List<Transaction> findByStatus(TransactionStatus status);

    /**
     * All transactions where the given user is either the buyer or the
     * seller, sorted newest first. Used to populate the "my transactions"
     * view that the user sees in their dashboard.
     */
    @EntityGraph(attributePaths = {"buyer", "seller"})
    @Query("SELECT t FROM Transaction t "
            + "WHERE t.buyer = :user OR t.seller = :user "
            + "ORDER BY t.createdAt DESC")
    List<Transaction> findByBuyerOrSeller(@Param("user") User user);


    /**
     * Overrides {@link org.springframework.data.jpa.repository.JpaRepository#findById(Object)}
     * to eagerly fetch buyer and seller in a single JOIN. Required because OSIV is
     * disabled — the controller maps the entity to a view after the transactional
     * boundary closes, and lazy access to {@code buyer}/{@code seller} would fail
     * with LazyInitializationException.
     */
    @EntityGraph(attributePaths = {"buyer", "seller"})
    @Override
    Optional<Transaction> findById(Long id);

    /**
     * Count of transactions in a given status — feeds the admin statistics
     * doughnut chart (one slice per status).
     */
    long countByStatus(TransactionStatus status);

    /**
     * How many transactions a user has been part of, as buyer or seller —
     * the "transactions" column on the admin User Management page.
     */
    @Query("SELECT COUNT(t) FROM Transaction t WHERE t.buyer = :user OR t.seller = :user")
    long countByBuyerOrSeller(@Param("user") User user);

    /**
     * How many transactions this user has cancelled since the given time — the
     * rolling-window count behind the cancellation-abuse rule. Counts only the
     * unilateral pre-funding cancels (the ones that set cancelledBy); rows
     * cancelled before the field existed have a null cancelledBy and honestly
     * do not count, because we do not know who cancelled them.
     */
    long countByCancelledByAndCancelledAtAfter(User cancelledBy, Instant since);

    /**
     * Sum of the platform fee (escrowFee) across all transactions in a given
     * status — the admin statistics "fee revenue" card passes COMPLETED. JPQL
     * SUM returns null when no rows match; the caller coalesces null to zero.
     */
    @Query("SELECT SUM(t.escrowFee) FROM Transaction t WHERE t.status = :status")
    BigDecimal sumEscrowFeeByStatus(@Param("status") TransactionStatus status);

    /**
     * Admin transaction search. Matches the term against the item title and
     * both parties' names and emails (case-insensitive, partial), OR the exact
     * numeric transaction ID when the term parses as a number (idTerm is that
     * parsed value, or null when the term isn't numeric). Buyer and seller are
     * eager-fetched so the results page can show their names outside the
     * transactional boundary (OSIV is disabled). Newest first.
     *
     * <p>A LIKE search is unindexed and fine at the current scale; if the table
     * grows very large this is the place to revisit (e.g. a full-text index).
     */
    @EntityGraph(attributePaths = {"buyer", "seller"})
    @Query("SELECT t FROM Transaction t "
            + "WHERE (:idTerm IS NOT NULL AND t.id = :idTerm) "
            + "   OR LOWER(t.itemTitle)      LIKE LOWER(CONCAT('%', :term, '%')) "
            + "   OR LOWER(t.buyer.fullName)  LIKE LOWER(CONCAT('%', :term, '%')) "
            + "   OR LOWER(t.seller.fullName) LIKE LOWER(CONCAT('%', :term, '%')) "
            + "   OR LOWER(t.buyer.email)     LIKE LOWER(CONCAT('%', :term, '%')) "
            + "   OR LOWER(t.seller.email)    LIKE LOWER(CONCAT('%', :term, '%')) "
            + "ORDER BY t.createdAt DESC")
    List<Transaction> searchTransactions(@Param("term") String term,
                                         @Param("idTerm") Long idTerm);
}