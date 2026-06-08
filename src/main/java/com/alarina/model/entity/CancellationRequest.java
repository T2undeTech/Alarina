package com.alarina.model.entity;

import com.alarina.model.enums.CancellationDecision;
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
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * A request by one party to cancel a funded (PAID) transaction by mutual
 * agreement — distinct from a dispute. Either the buyer or the seller may
 * raise one; the counterparty accepts (clean full refund, transaction
 * CANCELLED) or declines (the requester must then escalate to a dispute).
 *
 * <p>Bilateral by design — the same primitive the platform already uses for
 * Local Dispatch consent — so a party who changes their mind after funding
 * has an honest exit that does not consume the dispute queue.
 *
 * <p>One request per requester per transaction, enforced by the unique
 * (transaction_id, requester_id) constraint: each party gets a single
 * cancellation attempt over the transaction's lifetime. A withdrawn or
 * declined request therefore still occupies that party's one slot.
 *
 * <p>Set-once except for the decision fields: {@code decision},
 * {@code decidedAt}, and the optional {@code decisionReason} are written
 * once when the request is resolved. {@code requestedAt} doubles as the
 * creation timestamp, so no separate audit columns are carried.
 */
@Entity
@Table(name = "cancellation_requests",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_cancellation_tx_requester",
                columnNames = {"transaction_id", "requester_id"}))
public class CancellationRequest {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction this request seeks to cancel. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /** The party (buyer or seller) who raised the request. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "requester_id", nullable = false)
    private User requester;

    /** When the request was raised; doubles as the creation timestamp. */
    @Column(nullable = false, updatable = false)
    private Instant requestedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CancellationDecision decision;

    /** When the request was resolved; null while PENDING. */
    private Instant decidedAt;

    /**
     * Why the requester wants to cancel — required at request time (obs 10),
     * shown to the counterparty when they accept/decline and afterward, and to
     * an admin if the matter later escalates to a dispute. Nullable in the
     * column for any pre-obs-10 rows; new requests always carry one.
     */
    @Column(length = 1000)
    private String requestReason;

    /**
     * Free-text note supplied by the counterparty when declining (e.g.
     * "already shipped — tracking AB123"). Required at decline time (obs 10),
     * surfaced to the requester and to an admin reviewer if the requester then
     * raises a dispute.
     */
    @Column(length = 1000)
    private String decisionReason;

    // ── JPA LIFECYCLE CALLBACK ───────────────────────────────────────────

    @PrePersist
    protected void onCreate() {
        if (this.requestedAt == null) {
            this.requestedAt = Instant.now();
        }
        if (this.decision == null) {
            this.decision = CancellationDecision.PENDING;
        }
    }

    // ── GETTERS AND SETTERS ──────────────────────────────────────────────

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Transaction getTransaction() { return transaction; }
    public void setTransaction(Transaction transaction) { this.transaction = transaction; }

    public User getRequester() { return requester; }
    public void setRequester(User requester) { this.requester = requester; }

    public Instant getRequestedAt() { return requestedAt; }
    public void setRequestedAt(Instant requestedAt) { this.requestedAt = requestedAt; }

    public CancellationDecision getDecision() { return decision; }
    public void setDecision(CancellationDecision decision) { this.decision = decision; }

    public Instant getDecidedAt() { return decidedAt; }
    public void setDecidedAt(Instant decidedAt) { this.decidedAt = decidedAt; }

    public String getRequestReason() { return requestReason; }
    public void setRequestReason(String requestReason) { this.requestReason = requestReason; }

    public String getDecisionReason() { return decisionReason; }
    public void setDecisionReason(String decisionReason) { this.decisionReason = decisionReason; }
}