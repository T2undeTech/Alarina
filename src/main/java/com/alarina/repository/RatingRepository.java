package com.alarina.repository;

import com.alarina.model.entity.Rating;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Data-access layer for {@link Rating}.
 */
@Repository
public interface RatingRepository extends JpaRepository<Rating, Long> {

    /** Both ratings (up to 2) for a transaction. */
    List<Rating> findByTransaction(Transaction transaction);

    /** All ratings written about a user — used to compute their average score. */
    List<Rating> findByRatee(User ratee);
}