package com.alarina.model.entity;

import com.alarina.model.enums.RefundStatus;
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
 * A refund issued back to a buyer for a transaction — e.g. after a
 * cancellation, a successful dispute, or a return.
 *
 * <p>Modelled as @ManyToOne to Transaction: in principle a transaction
 * could have more than one refund (e.g. a partial refund followed by
 * another), so we don't constrain it to 1:1.
 *
 * <p>DECISION vs MONEY (the split this row embodies): the decision to refund
 * is made and finalised at the trigger site (a dispute resolution, a
 * cancellation acceptance, a completed return), which flips the transaction
 * and escrow to REFUNDED there and then — that part is not in doubt. THIS row
 * is the separate MONEY-MOVEMENT truth: it tracks whether the buyer's money has
 * actually gone back, PENDING -> INITIATING -> PROCESSING -> COMPLETED/FAILED,
 * with the terminal state confirmed by Paystack's refund webhook (verify-is-
 * truth, never the API response alone). A FAILED refund therefore does NOT
 * reverse the decision — the deal is still refunded — it means the money is
 * still owed to the buyer: admins are notified and the refund is requeueable.
 * It is never quietly dropped.
 *
 * <p>NEEDS_MANUAL is the off-ramp from that chain: a refund that cannot proceed
 * automatically (no real Paystack charge to refund against, or an amount-divergent
 * refund found at Paystack during reconciliation) and must be settled by an admin
 * by hand.
 *
 * <p>The amount is SNAPSHOTTED at creation from the resolving policy (fault-
 * based dispute figure, full held amount, agreed + buyer fee, etc.) and is
 * never recomputed downstream — the row records what was decided, not a figure
 * re-derived later.
 *
 * <p>Adopted in Phase 7 Stage 3: the entity predated its wiring (it was created
 * as scaffolding and nothing constructed or read it); Stage 3 brings it to life
 * via RefundService.
 */
@Entity
@Table(name = "refunds")
public class Refund {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction being refunded. Many refunds → one transaction. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false)
    private Transaction transaction;

    /**
     * The ORIGIN-CHARGE reference this refund is (or would be) issued against — the
     * transaction's SUCCESSFUL funding Payment's gatewayReference (an ALARINA-...
     * value for a real charge; a SIM-... value for a legacy simulated-era charge,
     * which is never POSTed - see RefundService), OR a named LEGACY-NO-CHARGE-TX-
     * {id} sentinel when no funding payment exists at all. The column is NOT NULL,
     * so the sentinel stands in for "no charge" rather than a null. It UNIFORMLY
     * means "the origin-charge reference this refund is (or would be) issued
     * against, or a named legacy sentinel when there is no funding charge."
     *
     * <p>UNIQUE, and that uniqueness is LOAD-BEARING: it structurally enforces the
     * v1 rule of ONE automated refund per transaction (a second automated refund on
     * the same charge cannot be inserted; the per-transaction sentinel keeps this
     * true for legacy rows too). This is why the refund webhook can be matched by
     * the origin-charge reference alone (confirmRefund). Wiring PARTIAL_REFUND
     * later - the only case producing multiple refunds on one transaction - MUST
     * migrate this key to something finer (e.g. the Paystack refund id) and drop
     * this unique constraint; until then, the constraint is the guarantee, not a
     * hope.
     */
    @Column(nullable = false, unique = true, length = 100)
    private String gatewayReference;

    /**
     * Paystack's own numeric refund id, from the Create Refund response (and
     * adopted by the stale-claim reconciler from List Refunds). Nullable: it is
     * null until the sweep POSTs, and can be null on a NEEDS_MANUAL row (never
     * sent to Paystack). Kept for audit/correlation with Paystack's dashboard and
     * List/Fetch Refund APIs - identifiers live here, never buried in reason.
     */
    @Column(length = 50)
    private String paystackRefundId;

    /**
     * The refund_reference string Paystack carries on the refund WEBHOOK payload.
     * DISTINCT from paystackRefundId: that is the numeric id the Create Refund /
     * List Refunds APIs return; THIS is the string identifier the webhook emits
     * (they are different values from different Paystack surfaces). Nullable and
     * audit-only: it is null until a refund webhook carrying it arrives (and the
     * pending event carries it as null), never used as a match key - the webhook
     * is matched by the origin-charge reference (gatewayReference). Stored purely
     * for cross-referencing our row against Paystack's webhook records.
     */
    @Column(length = 100)
    private String webhookRefundReference;

    /** The amount refunded, in Nigerian Naira. */
    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal amount;

    /** Why the refund was issued — free text, set by the service layer. */
    @Column(nullable = false, length = 500)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RefundStatus status;

    /** When the refund completed. Null until COMPLETED. */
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
            this.status = RefundStatus.PENDING;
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

    public String getPaystackRefundId() { return paystackRefundId; }
    public void setPaystackRefundId(String paystackRefundId) { this.paystackRefundId = paystackRefundId; }

    public String getWebhookRefundReference() { return webhookRefundReference; }
    public void setWebhookRefundReference(String webhookRefundReference) {
        this.webhookRefundReference = webhookRefundReference;
    }

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public RefundStatus getStatus() { return status; }
    public void setStatus(RefundStatus status) { this.status = status; }

    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}