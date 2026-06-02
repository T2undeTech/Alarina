package com.alarina.model.entity;

import com.alarina.model.enums.LogisticsStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The forward physical movement of goods from seller to buyer under
 * Local Dispatch Mode.
 *
 * <p>Linked @OneToOne to a Transaction — each LOCAL_DISPATCH transaction
 * has exactly one manual delivery record. This entity owns the FK.
 *
 * <p>As with return logistics, the carrier is informal so carrier
 * details are stored as free text. The actual handover is confirmed
 * separately via a DeliveryConfirmation (Chunk 4.1e) which holds the
 * delivery code.
 */
@Entity
@Table(name = "manual_deliveries")
public class ManualDelivery {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The transaction this delivery fulfils. One-to-one. */
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false, unique = true)
    private Transaction transaction;

    /** Name of the dispatch rider or bus driver carrying the goods. */
    @Column(nullable = false, length = 150)
    private String carrierName;

    /** Contact phone for the carrier. */
    @Column(nullable = false, length = 20)
    private String carrierPhone;

    /** Where the goods are being delivered to. */
    @Column(nullable = false, length = 500)
    private String deliveryAddress;

    /** Agreed cost of the delivery trip, in Nigerian Naira. Optional — the
     *  forward delivery fee is descriptive only and not part of the escrow. */
    @Column(precision = 15, scale = 2)
    private BigDecimal cost;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private LogisticsStatus status;

    private Instant assignedAt;
    private Instant deliveredAt;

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
            this.status = LogisticsStatus.PENDING;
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

    public String getCarrierName() { return carrierName; }
    public void setCarrierName(String carrierName) { this.carrierName = carrierName; }

    public String getCarrierPhone() { return carrierPhone; }
    public void setCarrierPhone(String carrierPhone) { this.carrierPhone = carrierPhone; }

    public String getDeliveryAddress() { return deliveryAddress; }
    public void setDeliveryAddress(String deliveryAddress) { this.deliveryAddress = deliveryAddress; }

    public BigDecimal getCost() { return cost; }
    public void setCost(BigDecimal cost) { this.cost = cost; }

    public LogisticsStatus getStatus() { return status; }
    public void setStatus(LogisticsStatus status) { this.status = status; }

    public Instant getAssignedAt() { return assignedAt; }
    public void setAssignedAt(Instant assignedAt) { this.assignedAt = assignedAt; }

    public Instant getDeliveredAt() { return deliveredAt; }
    public void setDeliveredAt(Instant deliveredAt) { this.deliveredAt = deliveredAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}