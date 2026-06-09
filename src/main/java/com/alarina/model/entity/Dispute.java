package com.alarina.model.entity;

import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeStatus;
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
 * A dispute raised against a transaction — e.g. the buyer claims the
 * item was not as described, or the seller claims the buyer is wrongly
 * withholding confirmation.
 *
 * <p>raisedBy is the user who opened the dispute (could be buyer or
 * seller). resolvedBy is the admin who closed it — null until resolved.
 */
@Entity
@Table(name = "disputes")
public class Dispute {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction under dispute. Many disputes → one transaction (rare, but possible over time). */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /** The user who opened the dispute — buyer or seller. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "raised_by_id", nullable = false)
    private User raisedBy;

    /** The admin who resolved the dispute. Null until resolved. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "resolved_by_id")
    private User resolvedBy;

    /** The complainant's description of the problem. */
    @Column(nullable = false, length = 2000)
    private String reason;

    /** The admin's written resolution notes — the internal record; carries the
     *  computed refund/partial amount. Null until resolved. */
    @Column(length = 2000)
    private String resolutionNotes;

    /** Optional resolution note shown only to the buyer. Null if left blank. */
    @Column(length = 2000)
    private String buyerNote;

    /** Optional resolution note shown only to the seller. Null if left blank. */
    @Column(length = 2000)
    private String sellerNote;

    /** The counterparty's response — the side of the party who did NOT raise
     *  the dispute, so the admin hears both before deciding. Null until they
     *  respond. */
    @Column(length = 2000)
    private String response;

    /** When the counterparty responded. Null until they respond. */
    private Instant respondedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DisputeStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DisputeOutcome outcome;

    private Instant resolvedAt;

    /** When an admin-placed hold is scheduled to lapse, after which the admin
     *  resumes the case to judge it. Non-null only while status is DEFERRED. */
    private Instant deferredUntil;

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
            this.status = DisputeStatus.OPEN;
        }
        if (this.outcome == null) {
            this.outcome = DisputeOutcome.PENDING;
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

    public User getRaisedBy() { return raisedBy; }
    public void setRaisedBy(User raisedBy) { this.raisedBy = raisedBy; }

    public User getResolvedBy() { return resolvedBy; }
    public void setResolvedBy(User resolvedBy) { this.resolvedBy = resolvedBy; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public String getResolutionNotes() { return resolutionNotes; }
    public void setResolutionNotes(String resolutionNotes) { this.resolutionNotes = resolutionNotes; }

    public String getBuyerNote() { return buyerNote; }
    public void setBuyerNote(String buyerNote) { this.buyerNote = buyerNote; }

    public String getSellerNote() { return sellerNote; }
    public void setSellerNote(String sellerNote) { this.sellerNote = sellerNote; }

    public DisputeStatus getStatus() { return status; }
    public void setStatus(DisputeStatus status) { this.status = status; }

    public DisputeOutcome getOutcome() { return outcome; }
    public void setOutcome(DisputeOutcome outcome) { this.outcome = outcome; }

    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }

    public Instant getDeferredUntil() { return deferredUntil; }
    public void setDeferredUntil(Instant deferredUntil) { this.deferredUntil = deferredUntil; }

    public String getResponse() { return response; }
    public void setResponse(String response) { this.response = response; }

    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}