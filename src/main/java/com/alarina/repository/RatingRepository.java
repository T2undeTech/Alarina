package com.alarina.repository;

import com.alarina.model.entity.Rating;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.RatingDirection;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link Rating}.
 *
 * <p>All single-and-list reads use @EntityGraph to eagerly fetch
 * transaction, rater, and ratee — required because the controller's
 * toView mapping touches all three (and spring.jpa.open-in-view is off).
 */
@Repository
public interface RatingRepository extends JpaRepository<Rating, Long> {

    /** Eager fetch transaction + rater + ratee for the controller's toView. */
    @Override
    @EntityGraph(attributePaths = {"transaction", "rater", "ratee"})
    Optional<Rating> findById(Long id);

    /** Both ratings (up to 2) for a transaction. */
    @EntityGraph(attributePaths = {"transaction", "rater", "ratee"})
    List<Rating> findByTransaction(Transaction transaction);

    /** All ratings written about a user — used to compute the user's average score. */
    @EntityGraph(attributePaths = {"transaction", "rater", "ratee"})
    List<Rating> findByRatee(User ratee);

    /** Used by the duplicate-rating check (one rating per direction per tx). */
    Optional<Rating> findByTransactionAndDirection(Transaction transaction,
                                                   RatingDirection direction);

    /**
     * The average received score for a user, computed in the database, or empty
     * when they have no ratings (JPQL AVG returns null on no rows). Backs the
     * service's averageFor(userId) — the light single-number read for the inline
     * star beside a party's name, avoiding loading every rating row.
     */
    @Query("SELECT AVG(r.score) FROM Rating r WHERE r.ratee = :user")
    Optional<Double> findAverageRatingForUser(@Param("user") User user);
}