package com.alarina.model.entity;

import com.alarina.model.enums.FaultType;
import com.alarina.model.enums.ReturnStatus;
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

import java.time.Instant;

/**
 * A buyer's request to return an item for a transaction.
 *
 * <p>The buyer raises it; the seller accepts or rejects. If accepted,
 * a ReturnLogistics record handles the physical movement of the item
 * back to the seller. If the parties can't agree, it escalates to a
 * dispute.
 *
 * <p>negotiationRounds tracks how many back-and-forth offers have been
 * made on return cost — capped by EscrowConstants.MAX_NEGOTIATION_ROUNDS,
 * after which it auto-escalates.
 */
@Entity
@Table(name = "return_requests")
public class ReturnRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction the buyer wants to return. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /**
     * The dispute that mandated this return, if any. NULL for ordinary
     * buyer-raised returns; non-null marks a return created by an admin's
     * FAVOUR_BUYER "refund after return" resolution. This is the single flag
     * that distinguishes a mandated return from a voluntary one — it drives
     * the reject/propose/escalate guards, the deadlock-monitor skip, and the
     * tx → REFUNDED flip on confirmReceived. Nullable: it is a new column on
     * an existing table, and existing rows predate it.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "dispute_id")
    private Dispute dispute;

    /**
     * Fault attribution carried over from the resolving dispute, for a
     * dispute-mandated return. Determines who bears the return shipping fee in
     * the out-of-band handshake (Section 4.3): SELLER_FAULT — seller owes the
     * full fee; SHARED — half; BUYER_FAULT — buyer pays their own, handshake
     * skipped. NULL for ordinary buyer-raised (voluntary) returns, which carry
     * no fault and skip the handshake naturally. Nullable: a new column on an
     * existing table, and voluntary returns legitimately have no value.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "fault_type", length = 20)
    private FaultType faultType;

    /** Why the buyer wants to return the item. */
    @Column(nullable = false, length = 2000)
    private String reason;

    /**
     * Where the buyer should ship the item back to — set by the seller when
     * accepting the return. The buyer is the shipper in the return direction,
     * so the seller's contribution at accept is the destination. A single
     * generous free-text field: address plus contact number and preferred
     * shipping method. Nullable: new column on an existing table, and unset
     * until the seller accepts. 4.3 may structure phone/method into fields.
     */
    @Column(length = 500)
    private String returnAddress;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ReturnStatus status;

    /** How many cost-negotiation rounds have happened so far. */
    @Column(nullable = false)
    private int negotiationRounds;

    private Instant respondedAt;
    private Instant completedAt;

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
            this.status = ReturnStatus.REQUESTED;
        }
        // negotiationRounds defaults to 0 (Java int default) — correct.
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

    public Dispute getDispute() { return dispute; }
    public void setDispute(Dispute dispute) { this.dispute = dispute; }

    public FaultType getFaultType() { return faultType; }
    public void setFaultType(FaultType faultType) { this.faultType = faultType; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public String getReturnAddress() { return returnAddress; }
    public void setReturnAddress(String returnAddress) { this.returnAddress = returnAddress; }

    public ReturnStatus getStatus() { return status; }
    public void setStatus(ReturnStatus status) { this.status = status; }

    public int getNegotiationRounds() { return negotiationRounds; }
    public void setNegotiationRounds(int negotiationRounds) { this.negotiationRounds = negotiationRounds; }

    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }

    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}