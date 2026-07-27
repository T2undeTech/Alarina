package com.alarina.model.entity;

import com.alarina.model.enums.AuditAction;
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
 * A single immutable record of a significant system event.
 *
 * <p>The audit log is append-only: rows are created and never updated or
 * deleted, so there is no @PreUpdate and no updatedAt.
 *
 * <p>The actor (the user who performed the action) is OPTIONAL — some
 * events are system-generated (a scheduled job auto-completing a
 * transaction) and have no human actor. Hence the @ManyToOne has no
 * 'optional = false' and the join column is nullable.
 */
@Entity
@Table(name = "audit_logs")
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /**
     * The user who performed the action — NULLABLE. System-generated
     * events (scheduled jobs, automated escalations) have no actor.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "actor_id")
    private User actor;

    /** The category of event — makes the log filterable. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 40)
    private AuditAction action;

    /** Free-text detail of exactly what happened. */
    @Column(nullable = false, length = 2000)
    private String description;

    /**
     * Optional reference to the affected entity, stored as free text
     * (e.g. "transaction:42", "user:17"). Not a foreign key — the audit
     * log must survive even if the referenced row is later removed, and
     * it points at many different entity types.
     */
    @Column(length = 100)
    private String targetReference;

    /**
     * Source IP of the request that produced this event, when there is
     * one. Nullable: system-generated events (startup seeding) have no
     * request. VARCHAR(45) fits the longest IPv6 textual form. A
     * structured column, not free text, because "all events from this
     * IP" is the most common forensic query and must be WHERE-able.
     */
    @Column(name = "ip_address", length = 45)
    private String ipAddress;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @PrePersist
    protected void onCreate() {
        this.createdAt = Instant.now();
    }

    // ── GETTERS AND SETTERS ──────────────────────────────────────────────

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public User getActor() { return actor; }
    public void setActor(User actor) { this.actor = actor; }

    public AuditAction getAction() { return action; }
    public void setAction(AuditAction action) { this.action = action; }

    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }

    public String getTargetReference() { return targetReference; }
    public void setTargetReference(String targetReference) { this.targetReference = targetReference; }

    public String getIpAddress() { return ipAddress; }
    public void setIpAddress(String ipAddress) { this.ipAddress = ipAddress; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}