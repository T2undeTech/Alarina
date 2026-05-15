package com.alarina.repository;

import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.TransactionStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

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
}