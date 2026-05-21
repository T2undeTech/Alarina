package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Rating;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.RatingDirection;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.repository.RatingRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The bilateral-reputation layer. Handles creating a rating from one
 * party about the other after a transaction concludes, and computing
 * a user's overall reputation summary (count + average).
 *
 * <p>Direction is derived from the rater's role on the transaction —
 * the caller doesn't have to (and shouldn't) supply it.
 */
@Service
public class RatingService {

    private static final Logger log = LoggerFactory.getLogger(RatingService.class);

    private final RatingRepository ratingRepository;
    private final TransactionRepository transactionRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;

    public RatingService(RatingRepository ratingRepository,
                         TransactionRepository transactionRepository,
                         UserRepository userRepository,
                         NotificationService notificationService) {
        this.ratingRepository = ratingRepository;
        this.transactionRepository = transactionRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
    }

    /** Service result bundling user + ratings + computed average for the controller. */
    public record UserRatingsResult(User user, List<Rating> ratings, Double averageScore) {}

    // ── Create a rating ─────────────────────────────────────────────────

    @Transactional(rollbackFor = Exception.class)
    public Rating createRating(Long txId, User rater, int score, String comment) {
        // Defensive re-validation; the DTO already enforces 1..5
        if (score < 1 || score > 5) {
            throw new EntityValidationException("Score must be between 1 and 5");
        }

        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        // Derive direction + ratee from the rater's role on this transaction
        RatingDirection direction;
        User ratee;
        if (tx.getBuyer().getId().equals(rater.getId())) {
            direction = RatingDirection.BUYER_TO_SELLER;
            ratee = tx.getSeller();
        } else if (tx.getSeller().getId().equals(rater.getId())) {
            direction = RatingDirection.SELLER_TO_BUYER;
            ratee = tx.getBuyer();
        } else {
            throw new AccessDeniedException(
                    "Only the buyer or seller can rate this transaction");
        }

        // Eligibility: tx must be concluded
        if (tx.getStatus() != TransactionStatus.COMPLETED
                && tx.getStatus() != TransactionStatus.REFUNDED) {
            throw new InvalidStateException(
                    "Ratings can only be left on a COMPLETED or REFUNDED transaction. "
                            + "Current: " + tx.getStatus());
        }

        // One rating per direction per tx
        if (ratingRepository.findByTransactionAndDirection(tx, direction).isPresent()) {
            throw new InvalidStateException(
                    "You have already rated this transaction");
        }

        Rating r = new Rating();
        r.setTransaction(tx);
        r.setRater(rater);
        r.setRatee(ratee);
        r.setDirection(direction);
        r.setScore(score);
        r.setComment(comment != null && !comment.isBlank() ? comment.trim() : null);
        Rating saved = ratingRepository.save(r);

        log.info("Rating created: id={}, txId={}, raterId={}, rateeId={}, score={}, direction={}",
                saved.getId(), txId, rater.getId(), ratee.getId(), score, direction);

        // Notify the recipient
        String body = "You received a " + score + "-star review on transaction \""
                + tx.getItemTitle() + "\".";
        if (comment != null && !comment.isBlank()) {
            body += " Comment: " + comment.trim();
        }
        notificationService.createInAppNotification(ratee, "New Rating Received", body);

        return saved;
    }

    // ── Fetch one ──────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public Rating fetchById(Long ratingId) {
        return ratingRepository.findById(ratingId)
                .orElseThrow(() -> new EntityValidationException(
                        "Rating not found: " + ratingId));
    }

    // ── Reputation summary for a user ──────────────────────────────────

    @Transactional(readOnly = true)
    public UserRatingsResult getRatingsForUser(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + userId));

        List<Rating> ratings = ratingRepository.findByRatee(user);

        Double average = null;
        if (!ratings.isEmpty()) {
            double raw = ratings.stream().mapToInt(Rating::getScore)
                    .average().getAsDouble();
            average = Math.round(raw * 100.0) / 100.0;  // 2-decimal precision
        }

        return new UserRatingsResult(user, ratings, average);
    }
}