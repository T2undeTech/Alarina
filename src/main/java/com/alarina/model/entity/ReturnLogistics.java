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
 * The physical movement of a returned item back from buyer to seller
 * (reverse logistics).
 *
 * <p>Linked @OneToOne to a ReturnRequest — each accepted return has
 * exactly one logistics record. This entity owns the FK; the
 * return_logistics table gets the return_request_id column.
 *
 * <p>The carrier is informal (a dispatch rider or interstate bus
 * driver), so we store free-text carrier details rather than linking
 * to a User. cost is who-pays-what for the return trip.
 */
@Entity
@Table(name = "return_logistics")
public class ReturnLogistics {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** The return this logistics record fulfils. One-to-one. */
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "return_request_id", nullable = false, unique = true)
    private ReturnRequest returnRequest;

    /** Name of the dispatch rider or bus driver carrying the item. */
    @Column(nullable = false, length = 150)
    private String carrierName;

    /** Contact phone for the carrier. */
    // Nullable: only Local Dispatch (rider) and legacy/NONE returns record a
    // carrier phone. Standard Courier returns record the sender's phone instead
    // (senderPhone below), so a courier return leaves this null — hence the
    // NOT NULL relaxation (migration #8 does the same on the live column).
    @Column(length = 20)
    private String carrierPhone;

    /**
     * Sender's (buyer's) contact phone for a Standard Courier return — the
     * courier leg's analogue of the rider phone. Nullable: only Standard Courier
     * returns record it; Local Dispatch and legacy/NONE returns use carrierPhone
     * (the rider's phone) instead.
     */
    @Column(name = "sender_phone", length = 20)
    private String senderPhone;

    /**
     * Vehicle registration of the dispatch rider / bus, for a Local Dispatch
     * return. Optional — some riders have no registered plate (mirrors the
     * schema's vehicle_info note). Nullable: only captured for Local Dispatch
     * returns, and a new column on an existing table.
     */
    @Column(name = "vehicle_reg", length = 20)
    private String vehicleReg;

    /**
     * Courier tracking number for a Standard Courier return — the return-leg
     * analogue of the forward tracking number. Nullable: Local Dispatch returns
     * use a collection code instead, so they carry no tracking number. Normalised
     * (trimmed + uppercased) and kept globally unique across forward and return
     * shipments by TrackingNumberService.
     */
    @Column(name = "tracking_number", length = 30)
    private String trackingNumber;

    /** Agreed cost of the return trip, in Nigerian Naira. */
    @Column(nullable = false, precision = 15, scale = 2)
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

    public ReturnRequest getReturnRequest() { return returnRequest; }
    public void setReturnRequest(ReturnRequest returnRequest) { this.returnRequest = returnRequest; }

    public String getCarrierName() { return carrierName; }
    public void setCarrierName(String carrierName) { this.carrierName = carrierName; }

    public String getCarrierPhone() { return carrierPhone; }
    public void setCarrierPhone(String carrierPhone) { this.carrierPhone = carrierPhone; }

    public String getSenderPhone() { return senderPhone; }
    public void setSenderPhone(String senderPhone) { this.senderPhone = senderPhone; }

    public String getVehicleReg() { return vehicleReg; }
    public void setVehicleReg(String vehicleReg) { this.vehicleReg = vehicleReg; }

    public String getTrackingNumber() { return trackingNumber; }
    public void setTrackingNumber(String trackingNumber) { this.trackingNumber = trackingNumber; }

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