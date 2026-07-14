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
     * Sum of the platform fee (escrowFee) across all transactions in a given
     * status — the admin statistics "fee revenue" card passes COMPLETED. JPQL
     * SUM returns null when no rows match; the caller coalesces null to zero.
     */
    @Query("SELECT SUM(t.escrowFee) FROM Transaction t WHERE t.status = :status")
    BigDecimal sumEscrowFeeByStatus(@Param("status") TransactionStatus status);
}