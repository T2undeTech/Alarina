package com.alarina.model.entity;

import com.alarina.model.enums.FraudCategory;
import com.alarina.model.enums.FraudReportStatus;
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
 * One party's report that the other party to a transaction is acting
 * fraudulently.
 *
 * <p>Transaction-bound by design, at ANY status including INITIATED: the party
 * gate is simply "the reporter is the buyer or the seller on this row". There is
 * no ACCEPTED requirement, because invitation-stage fraud is real — a seller can
 * solicit off-platform payment the moment they are invited, before any escrow
 * exists.
 *
 * <p>One report per reporter per transaction, enforced at the database level
 * (mirroring CancellationRequest's constraint). Known v1 limitation, accepted
 * deliberately: a closed report plus a genuinely new incident on the same
 * transaction has no re-filing channel. In practice the transaction is already
 * flagged, and fresh fraud usually surfaces as a dispute.
 *
 * <p>The reported user is NOT notified when a report is filed. A v1 report lands
 * no automatic consequence — it is pure admin signal — so no notification is
 * owed at filing, and telling them would tip off a fraudster mid-investigation
 * and expose the reporter to retaliation. If an admin then acts, the moderation
 * levers notify through their own machinery: consequence and notification stay
 * paired, at the point the consequence actually lands.
 *
 * <p>v1 is TEXT-ONLY. Evidence upload is deferred but LAUNCH-BLOCKING, not
 * optional: fraud evidence is characteristically off-platform (chat screenshots,
 * bank receipts for off-escrow demands, impersonation), which is exactly what
 * the transaction record does not contain. Deferring is defensible only because
 * we are pre-launch, the levers a report feeds are mostly reversible, and
 * reports persist so evidence can attach additively later.
 */
@Entity
@Table(name = "fraud_reports",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_fraud_report_reporter_tx",
                columnNames = {"transaction_id", "reporter_id"}))
public class FraudReport {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction the report arises from. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /** The party filing the report. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "reporter_id", nullable = false)
    private User reporter;

    /**
     * The party being reported — always the counterparty on the transaction.
     * Stored explicitly (rather than derived from the transaction each time) so
     * "reports against this user" is a single indexed query, which is what the
     * User Management page needs.
     */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "reported_id", nullable = false)
    private User reported;

    /** What kind of fraud. Intrinsic to the report; captured now or lost. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private FraudCategory category;

    /** What the reporter says happened. Required. */
    @Column(nullable = false, columnDefinition = "TEXT")
    private String details;

    /** Where the report stands. Terminal state is neutral by design. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private FraudReportStatus status;

    /** The admin who closed it, if closed. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "closed_by_id")
    private User closedBy;

    /** An admin's internal note — never shown to the reporter or the reported. */
    @Column(columnDefinition = "TEXT")
    private String adminNote;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    /** When it reached CLOSED. Null while open or under review. */
    private Instant closedAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = Instant.now();
        if (this.status == null) {
            this.status = FraudReportStatus.OPEN;
        }
    }

    // ── GETTERS AND SETTERS ──────────────────────────────────────────────

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public Transaction getTransaction() { return transaction; }
    public void setTransaction(Transaction transaction) { this.transaction = transaction; }

    public User getReporter() { return reporter; }
    public void setReporter(User reporter) { this.reporter = reporter; }

    public User getReported() { return reported; }
    public void setReported(User reported) { this.reported = reported; }

    public FraudCategory getCategory() { return category; }
    public void setCategory(FraudCategory category) { this.category = category; }

    public String getDetails() { return details; }
    public void setDetails(String details) { this.details = details; }

    public FraudReportStatus getStatus() { return status; }
    public void setStatus(FraudReportStatus status) { this.status = status; }

    public User getClosedBy() { return closedBy; }
    public void setClosedBy(User closedBy) { this.closedBy = closedBy; }

    public String getAdminNote() { return adminNote; }
    public void setAdminNote(String adminNote) { this.adminNote = adminNote; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getClosedAt() { return closedAt; }
    public void setClosedAt(Instant closedAt) { this.closedAt = closedAt; }
}