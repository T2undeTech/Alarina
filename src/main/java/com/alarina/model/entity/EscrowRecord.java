package com.alarina.model.entity;

import com.alarina.model.enums.EscrowStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The escrow holding for a single transaction.
 *
 * <p>Tracks the buyer's money through its lifecycle: awaiting payment →
 * held → released (to seller) or refunded (to buyer). This is separate
 * from the transaction's own status so the money's state can be reasoned
 * about independently.
 *
 * <p>Relationship: @OneToOne with Transaction. This entity owns the
 * foreign key (transaction_id column lives in escrow_records). The
 * relationship is one-directional — Transaction does not reference back.
 */
@Entity
@Table(name = "escrow_records")
public class EscrowRecord {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * The transaction this escrow record belongs to. @OneToOne because
     * each transaction has exactly one escrow record. This side owns the
     * FK — the escrow_records table gets the transaction_id column.
     * 'unique = true' enforces the 1:1 at the database level.
     */
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false, unique = true)
    private Transaction transaction;

    // ── AMOUNTS ──────────────────────────────────────────────────────────

    /** The amount held in escrow — the buyer's payment. NGN. */
    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal heldAmount;

    // ── STATE ────────────────────────────────────────────────────────────

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private EscrowStatus status;

    // ── LIFECYCLE TIMESTAMPS ─────────────────────────────────────────────

    private Instant heldAt;
    private Instant releasedAt;
    private Instant refundedAt;

    // ── AUDIT TIMESTAMPS ─────────────────────────────────────────────────

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    // ── JPA LIFECYCLE CALLBACKS ──────────────────────────────────────────

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.status == null) {
            this.status = EscrowStatus.AWAITING_PAYMENT;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    // ── GETTERS AND SETTERS ──────────────────────────────────────────────

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Transaction getTransaction() { return transaction; }
    public void setTransaction(Transaction transaction) { this.transaction = transaction; }

    public BigDecimal getHeldAmount() { return heldAmount; }
    public void setHeldAmount(BigDecimal heldAmount) { this.heldAmount = heldAmount; }

    public EscrowStatus getStatus() { return status; }
    public void setStatus(EscrowStatus status) { this.status = status; }

    public Instant getHeldAt() { return heldAt; }
    public void setHeldAt(Instant heldAt) { this.heldAt = heldAt; }

    public Instant getReleasedAt() { return releasedAt; }
    public void setReleasedAt(Instant releasedAt) { this.releasedAt = releasedAt; }

    public Instant getRefundedAt() { return refundedAt; }
    public void setRefundedAt(Instant refundedAt) { this.refundedAt = refundedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}