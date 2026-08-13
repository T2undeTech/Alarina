package com.alarina.model.entity;

import com.alarina.model.enums.PayoutStatus;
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
 * A seller payout: the record of transferring the seller's net proceeds to
 * their bank account (via a Paystack transfer) when a transaction completes.
 *
 * <p>Mirrors Payment (funding) on the payout side. It SNAPSHOTS the recipient
 * code and the amount at creation, so it is a self-contained record of "we sent
 * NGN X to recipient Y for transaction Z" - if the seller later changes their
 * bank account, this historical payout still shows where the money actually
 * went. The gatewayTransferReference is our idempotency key: the
 * transfer.success/failed webhook finds this row by it (row-locked) and
 * reconciles exactly once.
 *
 * <p>All new columns are nullable for ddl-auto=update against existing rows.
 */
@Entity
@Table(name = "payouts")
public class Payout {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction this payout settles. LAZY per the project's fetch rule. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /**
     * The Paystack recipient code the transfer targets - SNAPSHOTTED at creation
     * from the seller's User.paystackRecipientCode. Null only for a
     * PENDING_SELLER_SETUP payout (no recipient existed at completion); set when
     * the transfer is initiated. Stored plaintext (a public handle).
     */
    @Column(name = "recipient_code", length = 100)
    private String recipientCode;

    /**
     * The net amount to pay the seller (agreed amount minus the seller's 1% fee)
     * - SNAPSHOTTED at creation. In Naira (BigDecimal); the kobo conversion for
     * Paystack lives only in the adapter.
     */
    @Column(name = "amount", precision = 15, scale = 2)
    private BigDecimal amount;

    /**
     * OUR reference for the Paystack transfer (ALARINA-PAYOUT-{8hex}), generated
     * and persisted by the sweep BEFORE the POST /transfer call, so a crash
     * between initiate and mark-PENDING is safe (Paystack dedups on this
     * reference - the retry re-sends the same one and gets the same transfer).
     * The idempotency key the transfer webhook reconciles on. Null while
     * PENDING_SELLER_SETUP or QUEUED (no transfer yet); set at the moment of
     * initiation. Unique so a webhook maps to exactly one Payout.
     */
    @Column(name = "gateway_transfer_reference", length = 100, unique = true)
    private String gatewayTransferReference;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", length = 30)
    private PayoutStatus status;

    /** When the transfer was confirmed SUCCESSFUL (via webhook). Null until then. */
    @Column(name = "paid_at")
    private Instant paidAt;

    /** Last failure reason (from a transfer.failed webhook), for admin/seller visibility. */
    @Column(name = "failure_reason", columnDefinition = "TEXT")
    private String failureReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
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

    public String getRecipientCode() { return recipientCode; }
    public void setRecipientCode(String recipientCode) { this.recipientCode = recipientCode; }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public String getGatewayTransferReference() { return gatewayTransferReference; }
    public void setGatewayTransferReference(String gatewayTransferReference) {
        this.gatewayTransferReference = gatewayTransferReference;
    }

    public PayoutStatus getStatus() { return status; }
    public void setStatus(PayoutStatus status) { this.status = status; }

    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }

    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String failureReason) { this.failureReason = failureReason; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}