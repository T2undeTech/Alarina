package com.alarina.model.entity;

import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeReasonType;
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

    /**
     * The buyer's structured reason category (obs 9), layered on the free-text
     * reason above. Drives Confirm-Receipt visibility via impliesDelivered()
     * (obs 4). Nullable: set only on buyer-raised disputes — seller-raised and
     * legacy disputes carry null, which downstream reads as "no delivered-
     * signal" (the pre-obs-9 fall-through). Nullability is meaningful here, not
     * just an ddl-auto=update accommodation.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "reason_type", length = 30)
    private DisputeReasonType reasonType;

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

    /**
     * When the counterparty (the non-raiser) first had their say — by posting a
     * thread message, adding the legacy single response, or explicitly
     * acknowledging they have no further response (obs 19). Non-null means the
     * resolution gate is cleared on the response axis: the admin may resolve
     * without waiting out the response window. Distinct from respondedAt, which
     * is tied only to the legacy single-field response and predates the message
     * thread — this captures a response by ANY channel. Null until they respond.
     */
    private Instant counterpartyRespondedAt;

    /**
     * The deadline by which the counterparty must respond before the admin may
     * resolve on silence (obs 19). Set at creation to createdAt + the response
     * window (config, default 48h). The admin may resolve once the counterparty
     * has responded (counterpartyRespondedAt set) OR this instant has passed,
     * whichever comes first — so silence is a floor on the counterparty's
     * opportunity, not on resolution time. Pushed forward on resume from a
     * delivery-hold so a deferral can't consume the window (the counterparty
     * always gets un-deferred time to respond). Nullable: a new column on an
     * existing table; legacy disputes predate it and read null (treated as no
     * window — immediately resolvable, the pre-obs-19 behaviour).
     */
    private Instant responseDeadline;

    /**
     * When the one-shot "please respond" nudge was sent to the counterparty at
     * the response-window midpoint (obs 19, sub-stage 3). Set once, by the
     * scheduled monitor, then never again — this is a hard exactly-once guard,
     * NOT a time-window dedup like the stale-return monitor's. The flag is used
     * (rather than that window) deliberately: the nudge's goal is anti-fatigue
     * (one reminder, never a stream), and its clock — responseDeadline — shifts
     * forward when a delivery-hold resumes, so a window-dedup off it could
     * re-fire after the jump. Once this is set it stays set regardless of how
     * the deadline moves. Null until the nudge fires (or forever, if the
     * counterparty responds before the midpoint).
     */
    private Instant nudgeSentAt;

    /**
     * #16b — re-judgment round two. Set when an admin re-opens a RESOLVED
     * dispute because the seller reported the mandated-return item was wrong
     * (RESOLVED → UNDER_REVIEW). Its PRESENCE is the round-two marker: when
     * non-null, resolve() gates on reJudgmentRespondedAt instead of the
     * round-one counterparty fields, and the nudge monitor ignores this dispute
     * for free (round two never sets responseDeadline). The round-one fields
     * (counterpartyRespondedAt / responseDeadline) are frozen as history once
     * this is set — never re-stamped. Nullable: only re-judged disputes carry it.
     */
    private Instant reJudgmentOpenedAt;

    /**
     * #16b — when the BUYER responded to the seller's wrong-item claim in round
     * two. The buyer is the raiser of the original dispute, so this is
     * deliberately a raiser-relative gate — the INVERSE of round one, where the
     * gate clears on the non-raiser. Set by addMessage when the buyer posts
     * during re-judgment (reJudgmentOpenedAt != null). resolve() holds
     * re-resolution until this is non-null. No deadline pairs with it by design
     * (B-light): round two has an active admin and an engaged buyer, so there is
     * no first-contact deadlock to break — the gate waits for an actual response
     * rather than releasing on silence.
     */
    private Instant reJudgmentRespondedAt;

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

    public DisputeReasonType getReasonType() { return reasonType; }
    public void setReasonType(DisputeReasonType reasonType) { this.reasonType = reasonType; }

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

    public Instant getCounterpartyRespondedAt() { return counterpartyRespondedAt; }
    public void setCounterpartyRespondedAt(Instant counterpartyRespondedAt) {
        this.counterpartyRespondedAt = counterpartyRespondedAt;
    }

    public Instant getResponseDeadline() { return responseDeadline; }
    public void setResponseDeadline(Instant responseDeadline) {
        this.responseDeadline = responseDeadline;
    }

    public Instant getNudgeSentAt() { return nudgeSentAt; }
    public void setNudgeSentAt(Instant nudgeSentAt) { this.nudgeSentAt = nudgeSentAt; }

    public Instant getReJudgmentOpenedAt() { return reJudgmentOpenedAt; }
    public void setReJudgmentOpenedAt(Instant reJudgmentOpenedAt) {
        this.reJudgmentOpenedAt = reJudgmentOpenedAt;
    }

    public Instant getReJudgmentRespondedAt() { return reJudgmentRespondedAt; }
    public void setReJudgmentRespondedAt(Instant reJudgmentRespondedAt) {
        this.reJudgmentRespondedAt = reJudgmentRespondedAt;
    }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}