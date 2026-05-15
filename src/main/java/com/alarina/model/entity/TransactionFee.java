package com.alarina.model.entity;

import com.alarina.model.enums.FeePayer;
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
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * One side's share of the platform fee for a transaction.
 *
 * <p>Alarina charges a 2% total platform fee, split 50/50. Each
 * transaction therefore produces TWO transaction_fee rows: one with
 * payer = BUYER (1% of the agreed amount) and one with payer = SELLER
 * (1% of the agreed amount). Recording them as separate rows means each
 * side's fee — and whether it has been paid — is independently auditable.
 *
 * <p>The 'paid' flag drives the soft-block rule: a user with too many
 * unpaid fee rows is blocked from creating new transactions.
 */
@Entity
@Table(name = "transaction_fees")
public class TransactionFee {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction this fee belongs to. Many fees → one transaction. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /** Which party this fee row is charged to — BUYER or SELLER. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private FeePayer payer;

    /** This party's share of the fee, in Nigerian Naira (1% of agreed amount). */
    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    /** Whether this fee share has been settled. Drives the soft-block rule. */
    @Column(nullable = false)
    private boolean paid;

    /** When the fee was settled. Null until paid. */
    private Instant paidAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        // 'paid' defaults to false (Java boolean default) — correct for
        // a newly created, unsettled fee.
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

    public FeePayer getPayer() { return payer; }
    public void setPayer(FeePayer payer) { this.payer = payer; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public boolean isPaid() { return paid; }
    public void setPaid(boolean paid) { this.paid = paid; }

    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}