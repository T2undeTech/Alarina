package com.alarina.model.entity;

import com.alarina.model.enums.RatingDirection;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.Convert;
import jakarta.persistence.UniqueConstraint;
import com.alarina.util.AesConverter;

import java.time.Instant;

/**
 * A review left by one party about the other after a transaction.
 *
 * <p>A completed transaction can have up to two ratings — one
 * BUYER_TO_SELLER and one SELLER_TO_BUYER. rater is who wrote it;
 * ratee is who it is about.
 *
 * <p>No @PreUpdate / updatedAt: a rating is immutable once left. It is
 * created and never edited — only a createdAt is needed.
 */
@Entity
@Table(name = "ratings", uniqueConstraints = {
        @UniqueConstraint(
                name = "uk_ratings_tx_rater",
                columnNames = {"transaction_id", "rater_id"})
})

public class Rating {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction being reviewed. Many ratings → one transaction (up to 2). */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /** The user who wrote this rating. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "rater_id", nullable = false)
    private User rater;

    /** The user this rating is about. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "ratee_id", nullable = false)
    private User ratee;

    /** Which direction this review goes — buyer→seller or seller→buyer. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RatingDirection direction;

    /** Star score, 1 to 5. Validated in the service layer. */
    @Column(nullable = false)
    private int score;

    /** Optional free-text comment. */
    @Convert(converter = AesConverter.class)
    @Column(length = 6000)  // expanded for AES-GCM + base64 ciphertext overhead
    private String comment;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = Instant.now();
    }

    // ── GETTERS AND SETTERS ──────────────────────────────────────────────

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Transaction getTransaction() { return transaction; }
    public void setTransaction(Transaction transaction) { this.transaction = transaction; }

    public User getRater() { return rater; }
    public void setRater(User rater) { this.rater = rater; }

    public User getRatee() { return ratee; }
    public void setRatee(User ratee) { this.ratee = ratee; }

    public RatingDirection getDirection() { return direction; }
    public void setDirection(RatingDirection direction) { this.direction = direction; }

    public int getScore() { return score; }
    public void setScore(int score) { this.score = score; }

    public String getComment() { return comment; }
    public void setComment(String comment) { this.comment = comment; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}