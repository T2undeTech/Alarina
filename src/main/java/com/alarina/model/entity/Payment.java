package com.alarina.model.entity;

import com.alarina.model.enums.PaymentStatus;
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
 * A single payment attempt against the payment gateway (Paystack) for a
 * transaction.
 *
 * <p>A transaction can have more than one payment row — e.g. a failed
 * attempt followed by a successful one. Each row captures the gateway's
 * reference so the record can be reconciled against Paystack later.
 */
@Entity
@Table(name = "payments")
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction this payment is for. Many payments → one transaction. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /**
     * Paystack's unique reference for this charge. Used to reconcile and
     * to verify webhook callbacks. Unique across all payments.
     */
    @Column(nullable = false, unique = true, length = 100)
    private String gatewayReference;

    /** The amount charged, in Nigerian Naira. */
    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    /**
     * The Paystack hosted-checkout (authorization) URL for this PENDING payment,
     * stored at initiate so a repeat "Fund" click redirects to the same checkout
     * rather than minting a new Payment + a new Paystack initialize each time.
     * Null once the payment settles (its purpose is spent), and null for legacy
     * simulated payments. A Paystack reference is single-use, so a stale/expired
     * URL is never re-initialized under the same reference - the initiate flow
     * abandons the old Payment and creates a fresh one. Nullable (ddl-auto=update).
     */
    @Column(name = "authorization_url", length = 1000)
    private String authorizationUrl;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PaymentStatus status;

    /**
     * What this payment charges for — FUNDING (buyer escrow funding) or
     * SELLER_PLATFORM_FEE (seller pre-dispatch platform fee). Nullable so ddl-auto=update
     * can add it to existing rows; a one-time backfill sets all existing rows to
     * FUNDING (they are all funding charges), and every new row sets a purpose
     * explicitly, so after deploy this is effectively always populated. A null is
     * read as FUNDING at the confirmPayment routing fork (null-safe comparison);
     * the refund origin lookup requires an explicit FUNDING, which the one-time
     * backfill guarantees.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", length = 20)
    private com.alarina.model.enums.PaymentPurpose purpose;

    /** When the gateway confirmed the charge. Null until SUCCESSFUL. */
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
        if (this.status == null) {
            this.status = PaymentStatus.PENDING;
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

    public String getGatewayReference() { return gatewayReference; }
    public void setGatewayReference(String gatewayReference) { this.gatewayReference = gatewayReference; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public String getAuthorizationUrl() { return authorizationUrl; }
    public void setAuthorizationUrl(String authorizationUrl) { this.authorizationUrl = authorizationUrl; }

    public PaymentStatus getStatus() { return status; }
    public void setStatus(PaymentStatus status) { this.status = status; }

    public com.alarina.model.enums.PaymentPurpose getPurpose() { return purpose; }
    public void setPurpose(com.alarina.model.enums.PaymentPurpose purpose) { this.purpose = purpose; }

    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}