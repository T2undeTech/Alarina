package com.alarina.model.entity;

import com.alarina.model.enums.ModerationActionType;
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

import java.time.Instant;

/**
 * One admin moderation action against a user — the append-only, write-once
 * audit log for the whole moderation feature (warn, restrict, suspend,
 * deactivate, and their reversals). A user accumulates many events over time.
 *
 * <p>This table is the HISTORY (the narrative of what was done and why). It is
 * NOT the source of current state: whether a user is currently restricted or
 * suspended is derived from the users-row timestamps, not by replaying these
 * rows. Every ModerationService action writes the users timestamp AND appends
 * one of these rows in the same transaction, so the two can never diverge.
 *
 * <p>Admin-only: only ever surfaced on the admin User Management page. Events
 * are appended, never edited (no updatedAt).
 *
 * House style: hand-written accessors, Instant + PrePersist, no Lombok.
 */
@Entity
@Table(name = "moderation_events")
public class ModerationEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The user this action was taken against. */
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    /**
     * The admin who took the action, or NULL when the action was taken
     * automatically by a system rule (e.g. the cancellation-abuse limit).
     * Nullable deliberately: an automatic action has no human behind it, and
     * attributing it to an admin who did not decide it would be a lie in the
     * audit log. The history renders a null issuer as "Automatic (system rule)".
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "issued_by_id")
    private User issuedBy;

    /** Which action this row records. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private ModerationActionType actionType;

    /** Why the action was taken. Required for the acting actions; null for lifts. */
    @Column(columnDefinition = "TEXT")
    private String reason;

    /**
     * For time-boxed actions (restrict, suspend): when the effect was set to
     * end, captured at action time for the history. Null for warn/deactivate/
     * lifts. This is a historical record of what was set, NOT the live state —
     * the live "until" lives on the users row.
     */
    @Column
    private Instant effectiveUntil;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = Instant.now();
    }

    // ── GETTERS AND SETTERS ──────────────────────────────────────────────

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public User getUser() { return user; }
    public void setUser(User user) { this.user = user; }

    public User getIssuedBy() { return issuedBy; }
    public void setIssuedBy(User issuedBy) { this.issuedBy = issuedBy; }

    public ModerationActionType getActionType() { return actionType; }
    public void setActionType(ModerationActionType actionType) { this.actionType = actionType; }

    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }

    public Instant getEffectiveUntil() { return effectiveUntil; }
    public void setEffectiveUntil(Instant effectiveUntil) { this.effectiveUntil = effectiveUntil; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}