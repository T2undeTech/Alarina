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

        // Party check first (its own exception type). directionFor throws
        // AccessDeniedException if the rater is neither buyer nor seller.
        RatingDirection direction = directionFor(tx, rater);
        User ratee = (direction == RatingDirection.BUYER_TO_SELLER)
                ? tx.getSeller() : tx.getBuyer();

        // State + duplicate checks share ONE predicate with canRate (below), so
        // the write-guard and the button's visibility can never diverge. A
        // non-null reason means blocked; createRating turns it into the throw,
        // canRate turns it into false.
        String blockReason = ratingBlockReason(tx, direction);
        if (blockReason != null) {
            throw new InvalidStateException(blockReason);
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

    // ── Shared eligibility (one source of truth) ────────────────────────

    /**
     * The rater's direction on this transaction, or an AccessDeniedException if
     * they are neither the buyer nor the seller. Used by both createRating and
     * canRate so the party rule is defined once.
     */
    private RatingDirection directionFor(Transaction tx, User rater) {
        if (tx.getBuyer().getId().equals(rater.getId())) {
            return RatingDirection.BUYER_TO_SELLER;
        } else if (tx.getSeller().getId().equals(rater.getId())) {
            return RatingDirection.SELLER_TO_BUYER;
        }
        throw new AccessDeniedException(
                "Only the buyer or seller can rate this transaction");
    }

    /**
     * Why a rating in the given direction is blocked, or null if it is allowed.
     * The SINGLE source of truth for rating eligibility (state + duplicate):
     * createRating throws on a non-null reason, canRate returns false on one, so
     * the write-guard and the button's visibility cannot drift apart. Party
     * membership is checked separately by directionFor (different exception type).
     */
    private String ratingBlockReason(Transaction tx, RatingDirection direction) {
        if (tx.getStatus() != TransactionStatus.COMPLETED
                && tx.getStatus() != TransactionStatus.REFUNDED) {
            return "Ratings can only be left on a COMPLETED or REFUNDED transaction. "
                    + "Current: " + tx.getStatus();
        }
        if (ratingRepository.findByTransactionAndDirection(tx, direction).isPresent()) {
            return "You have already rated this transaction";
        }
        return null;
    }

    // ── Read-only helpers for the Thymeleaf rating UI ───────────────────

    /**
     * Whether this user may rate this transaction right now — a party to it,
     * the transaction is COMPLETED/REFUNDED, and they have not already rated in
     * their direction. Reuses the SAME predicate createRating enforces, so the
     * "Rate now" button shows exactly when the write would succeed. Not a party
     * → false (not an error: the button simply doesn't show). Read-only.
     */
    @Transactional(readOnly = true)
    public boolean canRate(Long txId, User user) {
        Transaction tx = transactionRepository.findById(txId).orElse(null);
        if (tx == null) {
            return false;
        }
        RatingDirection direction;
        try {
            direction = directionFor(tx, user);
        } catch (AccessDeniedException notAParty) {
            return false;
        }
        return ratingBlockReason(tx, direction) == null;
    }

    /**
     * The ratings already left on a transaction (at most two, one per
     * direction) — lets a detail page show "you rated 4 stars" instead of the
     * button once a party has rated. Read-only; EntityGraph-fetched by the
     * repository so rater/ratee/transaction are safe to read after the tx closes.
     */
    @Transactional(readOnly = true)
    public List<Rating> ratingsForTransaction(Long txId) {
        Transaction tx = transactionRepository.findById(txId).orElse(null);
        if (tx == null) {
            return List.of();
        }
        return ratingRepository.findByTransaction(tx);
    }

    /**
     * A user's average received score, rounded to 2 decimals, or null if they
     * have no ratings yet. A light single-number read for the inline star beside
     * a party's name on the transaction-detail pages - uses the repository's AVG
     * query directly, rather than loading every rating row (which getRatingsForUser
     * does when the full list is actually needed). Read-only.
     */
    @Transactional(readOnly = true)
    public Double averageFor(Long userId) {
        User user = userRepository.findById(userId).orElse(null);
        if (user == null) {
            return null;
        }
        return ratingRepository.findAverageRatingForUser(user)
                .map(avg -> Math.round(avg * 100.0) / 100.0)
                .orElse(null);
    }
}