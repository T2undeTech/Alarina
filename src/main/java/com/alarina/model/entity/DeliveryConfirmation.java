package com.alarina.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * The delivery-code confirmation for a Local Dispatch Mode transaction.
 *
 * <p>When goods are dispatched via Local Dispatch, a short code is
 * generated. The buyer gives this code to the dispatch rider only on
 * physically receiving the goods; the rider/seller enters it to confirm
 * handover, which is what releases the escrow. This entity stores that
 * code and whether it has been confirmed.
 *
 * <p>Linked @OneToOne to Transaction — one confirmation per transaction.
 */
@Entity
@Table(name = "delivery_confirmations")
public class DeliveryConfirmation {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction this confirmation belongs to. One-to-one. */
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false, unique = true)
    private Transaction transaction;

    /**
     * The delivery code - the buyer's release key. The buyer enters it on the
     * platform after receiving the item to release the escrow. Private to the
     * buyer; it is NOT given to the rider (the identity code below is the
     * rider-facing one).
     */
    @Column(nullable = false, length = 20)
    private String deliveryCode;

    /**
     * The identity code - a doorstep identity check the dispatch rider matches
     * offline before handing the item over. The seller gives it to the rider;
     * the buyer shows it at the door; the rider checks they match. It is NEVER
     * entered on the platform - no verification path, no counter, no lock.
     * Nullable because rows created before this feature (ddl-auto=update) have
     * none; the display simply omits it for those.
     */
    @Column(name = "identity_code", length = 20)
    private String identityCode;

    /** Whether the code has been successfully entered. */
    @Column(nullable = false)
    private boolean confirmed;

    /** How many wrong code attempts have been made — a security signal. */
    @Column(nullable = false)
    private int failedAttempts;

    // Set when the locked-out party taps "Request unlock", cleared when an
    // admin resets the lock. Drives the button state (single source of truth).
    // Nullable for ddl-auto=update on existing rows; read as false when null.
    @Column(name = "unlock_requested")
    private Boolean unlockRequested;

    /** When the code was successfully confirmed. Null until confirmed. */
    private Instant confirmedAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        // confirmed defaults to false, failedAttempts to 0 — both correct.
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

    public String getDeliveryCode() { return deliveryCode; }
    public void setDeliveryCode(String deliveryCode) { this.deliveryCode = deliveryCode; }

    public String getIdentityCode() { return identityCode; }
    public void setIdentityCode(String identityCode) { this.identityCode = identityCode; }

    public boolean isConfirmed() { return confirmed; }
    public void setConfirmed(boolean confirmed) { this.confirmed = confirmed; }

    public int getFailedAttempts() { return failedAttempts; }
    public void setFailedAttempts(int failedAttempts) { this.failedAttempts = failedAttempts; }

    public Instant getConfirmedAt() { return confirmedAt; }
    public void setConfirmedAt(Instant confirmedAt) { this.confirmedAt = confirmedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public Boolean getUnlockRequested() { return unlockRequested; }
    public void setUnlockRequested(Boolean unlockRequested) { this.unlockRequested = unlockRequested; }
}