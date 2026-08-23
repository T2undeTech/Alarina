package com.alarina.model.entity;

import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.PickupType;
import com.alarina.model.enums.TransactionStatus;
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
import java.time.LocalDate;

/**
 * The core record of a deal between a buyer and a seller.
 *
 * <p>A transaction is the spine of the system: the escrow record, payment,
 * fees, disputes, deliveries, and ratings all hang off it. Its status
 * field is a finite-state machine driven by the service layer.
 *
 * <p>Relationships: buyer and seller are both @ManyToOne references to
 * User — the same person could be the buyer in one transaction and the
 * seller in another.
 *
 * <p>New in S3.0: persisted escrow fee (immutable record of the 2% charged
 * at creation), Mutual Consent flags for LOCAL_DISPATCH gating per thesis
 * §3.10.1, and the buyer-specified delivery deadline.
 */
@Entity
@Table(name = "transactions")
public class Transaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ── PARTIES ──────────────────────────────────────────────────────────

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "buyer_id", nullable = false)
    private User buyer;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "seller_id", nullable = false)
    private User seller;

    // ── DEAL DETAILS ─────────────────────────────────────────────────────

    @Column(nullable = false, length = 200)
    private String itemTitle;

    @Column(nullable = false, length = 2000)
    private String itemDescription;

    /**
     * The agreed price of the item, in Nigerian Naira.
     * DECIMAL(15,2) — never use float/double for money.
     */
    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal agreedAmount;

    /**
     * The platform fee charged at creation, in Nigerian Naira. Computed
     * as agreedAmount * 0.02 (ESCROW_FEE_RATE per thesis §3.10.1) and
     * persisted so the buyer's funding obligation is fixed regardless
     * of any future fee-rate policy change.
     */
    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal escrowFee;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DeliveryMode deliveryMode;

    /**
     * For LOCAL_DISPATCH transactions only: tracks whether the buyer has
     * confirmed the Mutual Consent Requirement. Defaults to false on
     * creation; set true via the consent flow. STANDARD_COURIER and
     * PICKUP transactions bypass this gate.
     */
    @Column(nullable = false)
    private boolean buyerDispatchConsented = false;

    /**
     * For LOCAL_DISPATCH transactions only: tracks whether the seller
     * has confirmed the Mutual Consent Requirement. Defaults to false
     * on creation.
     */
    @Column(nullable = false)
    private boolean sellerDispatchConsented = false;

    /**
     * Timestamp at which both consent flags became true. Null while
     * either party is still outstanding, or for STANDARD_COURIER /
     * PICKUP transactions which never require consent. Set atomically
     * by the consent service when the second party consents.
     */
    private Instant consentRecordedAt;

    /**
     * Buyer-specified delivery deadline date. Required at creation and
     * validated as strictly future (>= tomorrow) per thesis §3.10.1.
     * Used by the dispatch-SLA monitoring logic to detect stalled
     * seller fulfilment.
     */
    @Column(nullable = false)
    private LocalDate deliveryDeadline;

    /**
     * The buyer's delivery address, captured at creation and shown to the
     * seller. Required for shipped modes (STANDARD_COURIER, LOCAL_DISPATCH);
     * null for PICKUP (collected in person) and for rows created before this
     * field existed.
     */
    @Column(length = 500)
    private String deliveryAddress;

    /**
     * PICKUP only: the kind of in-person handover (STORE or MEETUP).
     * STRUCTURED CAPTURE ONLY (pickup-split stage): recorded at creation
     * because the category can't be reconstructed later from the free-text
     * location; it deliberately gates and branches NOTHING — every
     * behavioral check keys on deliveryMode == PICKUP alone. Required for
     * new PICKUP transactions (enforced in TransactionService); null for
     * non-PICKUP modes and for PICKUP rows created before the split.
     */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private PickupType pickupType;

    /**
     * PICKUP only: where the handover happens — the store address (STORE)
     * or the agreed meeting place (MEETUP). Entered by the buyer at
     * creation; the seller's accept attests it. Null for non-PICKUP modes
     * and for pre-split PICKUP rows.
     */
    @Column(length = 500)
    private String pickupLocation;

    /**
     * STANDARD_COURIER only: the courier service and its tracking number,
     * captured at dispatch (the create form promises a tracking number).
     * Deliberately inline rather than a parallel table: unlike LOCAL_DISPATCH
     * — which has a dedicated ManualDelivery row carrying carrier, delivery
     * code, and per-direction state — a courier shipment's state is just two
     * strings, so it lives on the transaction. Null for LOCAL_DISPATCH (uses
     * a delivery code) and PICKUP (collected in person); the tracking
     * invariant in the lifecycle callbacks enforces that asymmetry.
     */
    @Column(length = 150)
    private String courierName;

    @Column(length = 100)
    private String trackingNumber;

    // ── STATE ────────────────────────────────────────────────────────────

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private TransactionStatus status;

    /**
     * Why the transaction was unilaterally cancelled before funding (obs 10).
     * Required when either party cancels an ACCEPTED transaction; null for a
     * buyer's pre-acceptance (INITIATED) cancel, which needs no reason, and for
     * transactions that never took this path. Mutual (PAID) cancellations carry
     * their reason on the CancellationRequest instead.
     */
    @Column(length = 1000)
    private String cancellationReason;

    /**
     * Who cancelled this transaction (buyer or seller), for the unilateral
     * pre-funding cancel path. Nullable: rows cancelled before this field
     * existed have no record of who did it, and rows never cancelled have none
     * either. The cancellation-abuse rule counts a user's cancellations from
     * this field, so pre-existing CANCELLED rows honestly do not count — we
     * genuinely do not know who cancelled them.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cancelled_by_id")
    private User cancelledBy;

    // ── LIFECYCLE TIMESTAMPS ─────────────────────────────────────────────

    private Instant acceptedAt;
    private Instant paidAt;
    private Instant dispatchedAt;
    private Instant deliveredAt;
    /**
     * When the delivery-grace-expiry warning was sent (the monitor's Stage A).
     * Null until the grace lapses with neither party acting; set once, then it
     * both anchors the 24-hour auto-completion countdown (STANDARD_COURIER only)
     * and unlocks the seller's own dispute option (both warned modes). Never set
     * for PICKUP, which has no delivery grace.
     */
    private Instant graceExpiryWarnedAt;
    private Instant completedAt;

    /**
     * When the transaction was cancelled. Paired with cancelledBy; the
     * cancellation-abuse rule counts a user's cancellations in a rolling
     * 24-hour window off this timestamp.
     */
    private Instant cancelledAt;

    // ── AUDIT TIMESTAMPS ─────────────────────────────────────────────────

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    // ── JPA LIFECYCLE CALLBACKS ──────────────────────────────────────────

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.status == null) {
            this.status = TransactionStatus.INITIATED;
        }
        validateTrackingInvariant();
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
        validateTrackingInvariant();
    }

    /**
     * Cross-field invariant for courier tracking, enforced at the persistence
     * boundary so it holds no matter which code path mutates the entity:
     *   • Non-STANDARD_COURIER transactions must NOT carry courier/tracking
     *     (LOCAL_DISPATCH uses a delivery code; PICKUP is collected in person).
     *   • A STANDARD_COURIER transaction that has been dispatched MUST carry a
     *     tracking number.
     * (Rows dispatched before this feature existed are backfilled once so they
     * satisfy the second rule — see the migration note in the build.)
     */
    private void validateTrackingInvariant() {
        if (this.deliveryMode != DeliveryMode.STANDARD_COURIER) {
            if (this.trackingNumber != null || this.courierName != null) {
                throw new IllegalStateException(
                        "Courier/tracking details are only valid for STANDARD_COURIER "
                                + "transactions (id=" + id + ", mode=" + deliveryMode + ")");
            }
        } else if (this.dispatchedAt != null
                && (this.trackingNumber == null || this.trackingNumber.isBlank())) {
            throw new IllegalStateException(
                    "A dispatched STANDARD_COURIER transaction must have a tracking number "
                            + "(id=" + id + ")");
        }
    }

    // ── GETTERS AND SETTERS ──────────────────────────────────────────────

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public User getBuyer() { return buyer; }
    public void setBuyer(User buyer) { this.buyer = buyer; }

    public User getSeller() { return seller; }
    public void setSeller(User seller) { this.seller = seller; }

    public String getItemTitle() { return itemTitle; }
    public void setItemTitle(String itemTitle) { this.itemTitle = itemTitle; }

    public String getItemDescription() { return itemDescription; }
    public void setItemDescription(String itemDescription) { this.itemDescription = itemDescription; }

    public BigDecimal getAgreedAmount() { return agreedAmount; }
    public void setAgreedAmount(BigDecimal agreedAmount) { this.agreedAmount = agreedAmount; }

    public BigDecimal getEscrowFee() { return escrowFee; }
    public void setEscrowFee(BigDecimal escrowFee) { this.escrowFee = escrowFee; }

    public DeliveryMode getDeliveryMode() { return deliveryMode; }
    public void setDeliveryMode(DeliveryMode deliveryMode) { this.deliveryMode = deliveryMode; }

    public boolean isBuyerDispatchConsented() { return buyerDispatchConsented; }
    public void setBuyerDispatchConsented(boolean buyerDispatchConsented) { this.buyerDispatchConsented = buyerDispatchConsented; }

    public boolean isSellerDispatchConsented() { return sellerDispatchConsented; }
    public void setSellerDispatchConsented(boolean sellerDispatchConsented) { this.sellerDispatchConsented = sellerDispatchConsented; }

    public Instant getConsentRecordedAt() { return consentRecordedAt; }
    public void setConsentRecordedAt(Instant consentRecordedAt) { this.consentRecordedAt = consentRecordedAt; }

    public LocalDate getDeliveryDeadline() { return deliveryDeadline; }
    public void setDeliveryDeadline(LocalDate deliveryDeadline) { this.deliveryDeadline = deliveryDeadline; }

    public String getDeliveryAddress() { return deliveryAddress; }
    public void setDeliveryAddress(String deliveryAddress) { this.deliveryAddress = deliveryAddress; }

    public PickupType getPickupType() { return pickupType; }
    public void setPickupType(PickupType pickupType) { this.pickupType = pickupType; }

    public String getPickupLocation() { return pickupLocation; }
    public void setPickupLocation(String pickupLocation) { this.pickupLocation = pickupLocation; }

    public String getCourierName() { return courierName; }
    public void setCourierName(String courierName) { this.courierName = courierName; }

    public String getTrackingNumber() { return trackingNumber; }
    public void setTrackingNumber(String trackingNumber) { this.trackingNumber = trackingNumber; }

    public TransactionStatus getStatus() { return status; }
    public void setStatus(TransactionStatus status) { this.status = status; }

    public String getCancellationReason() { return cancellationReason; }
    public void setCancellationReason(String cancellationReason) { this.cancellationReason = cancellationReason; }

    public User getCancelledBy() { return cancelledBy; }
    public void setCancelledBy(User cancelledBy) { this.cancelledBy = cancelledBy; }

    public Instant getCancelledAt() { return cancelledAt; }
    public void setCancelledAt(Instant cancelledAt) { this.cancelledAt = cancelledAt; }

    public Instant getAcceptedAt() { return acceptedAt; }
    public void setAcceptedAt(Instant acceptedAt) { this.acceptedAt = acceptedAt; }

    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }

    public Instant getDispatchedAt() { return dispatchedAt; }
    public void setDispatchedAt(Instant dispatchedAt) { this.dispatchedAt = dispatchedAt; }

    public Instant getDeliveredAt() { return deliveredAt; }
    public void setDeliveredAt(Instant deliveredAt) { this.deliveredAt = deliveredAt; }

    public Instant getGraceExpiryWarnedAt() { return graceExpiryWarnedAt; }
    public void setGraceExpiryWarnedAt(Instant graceExpiryWarnedAt) { this.graceExpiryWarnedAt = graceExpiryWarnedAt; }

    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}