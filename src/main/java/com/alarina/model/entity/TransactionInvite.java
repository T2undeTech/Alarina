package com.alarina.model.entity;

import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.InviteIntent;
import com.alarina.model.enums.InviteStatus;
import com.alarina.model.enums.PickupType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * An in-platform transaction invitation from one registered user to
 * another. Distinct from {@link ReferralLink}: ReferralLink brings
 * non-users in; TransactionInvite is between existing users and
 * carries optional transaction preview details.
 */
@Entity
@Table(name = "transaction_invites", indexes = {
        @Index(name = "idx_invites_recipient_status", columnList = "recipient_id, status"),
        @Index(name = "idx_invites_sender", columnList = "sender_id")
})
public class TransactionInvite {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "sender_id", nullable = false)
    private User sender;

    /**
     * The recipient, once known. NULLABLE by design: a token-based invite
     * link may be opened by someone who has no account yet — they sign up
     * first, and the new account is bound here at that point. For an invite
     * sent to an already-registered user, this is set at creation.
     */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "recipient_id")
    private User recipient;

    /** What the sender typed to locate the recipient (email or phone). Stored for audit. */
    @Column(name = "recipient_identifier", nullable = false, length = 100)
    private String recipientIdentifier;

    /**
     * The unique token embedded in the shareable invite URL. Nullable at the
     * column level (ddl-auto can't retrofit NOT NULL onto existing rows), but
     * always set for invites created from this feature forward. Unique so a
     * token resolves to exactly one invite.
     */
    @Column(name = "token", unique = true, length = 100)
    private String token;

    /** Optional preview of the item the sender wants to transact for. */
    @Column(name = "item_title", length = 200)
    private String itemTitle;

    /** Optional proposed transaction amount. Mapped to the transaction's
     *  agreedAmount when the invite is accepted (proposed until accepted,
     *  agreed after — the mapping at acceptance IS that transition). */
    @Column(name = "proposed_amount", precision = 15, scale = 2)
    private BigDecimal proposedAmount;

    /** Full item description carried into the transaction at acceptance.
     *  Nullable at the column level (ddl-auto), but required by the send form
     *  for invites created from this feature forward. */
    @Column(name = "item_description", length = 2000)
    private String itemDescription;

    /** Delivery mode for the transaction created at acceptance. */
    @Enumerated(EnumType.STRING)
    @Column(name = "delivery_mode", length = 20)
    private DeliveryMode deliveryMode;

    /** Delivery deadline for the transaction created at acceptance. */
    @Column(name = "delivery_deadline")
    private LocalDate deliveryDeadline;

    /** Delivery address — required (at send time) for courier and
     *  local-dispatch modes; null for pickup. */
    @Column(name = "delivery_address", length = 500)
    private String deliveryAddress;

    /** Pickup type (STORE/MEETUP) — set only when deliveryMode is PICKUP. */
    @Enumerated(EnumType.STRING)
    @Column(name = "pickup_type", length = 20)
    private PickupType pickupType;

    /** Pickup location — set only when deliveryMode is PICKUP. */
    @Column(name = "pickup_location", length = 500)
    private String pickupLocation;

    /** Which side the sender wants to play in the resulting transaction. */
    @Enumerated(EnumType.STRING)
    @Column(name = "intent", length = 30)
    private InviteIntent intent;

    /** Personal note from sender to recipient. */
    @Column(name = "message", length = 500)
    private String message;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private InviteStatus status;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "rejected_at")
    private Instant rejectedAt;

    @Column(name = "rejection_reason", length = 500)
    private String rejectionReason;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** When true, the sender has hidden this settled invite from their list.
     *  Nullable: null means never hidden (every pre-column row). Soft delete
     *  only — an ACCEPTED invite is a live transaction's origin record. */
    @Column(name = "hidden")
    private Boolean hidden;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.status == null) this.status = InviteStatus.PENDING;
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    /** True if expiration has passed. */
    public boolean isExpired() {
        return Instant.now().isAfter(expiresAt);
    }

    // ── Getters and setters ───────────────────────────────────────────

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public User getSender() { return sender; }
    public void setSender(User sender) { this.sender = sender; }

    public User getRecipient() { return recipient; }
    public void setRecipient(User recipient) { this.recipient = recipient; }

    public String getRecipientIdentifier() { return recipientIdentifier; }
    public void setRecipientIdentifier(String recipientIdentifier) { this.recipientIdentifier = recipientIdentifier; }

    public String getItemTitle() { return itemTitle; }
    public void setItemTitle(String itemTitle) { this.itemTitle = itemTitle; }

    public BigDecimal getProposedAmount() { return proposedAmount; }
    public void setProposedAmount(BigDecimal proposedAmount) { this.proposedAmount = proposedAmount; }

    public InviteIntent getIntent() { return intent; }
    public void setIntent(InviteIntent intent) { this.intent = intent; }

    public String getMessage() { return message; }
    public void setMessage(String message) { this.message = message; }

    public InviteStatus getStatus() { return status; }
    public void setStatus(InviteStatus status) { this.status = status; }

    public Boolean getHidden() { return hidden; }
    public void setHidden(Boolean hidden) { this.hidden = hidden; }

    /** True only when explicitly hidden — null (never hidden) reads as false. */
    public boolean isHidden() { return Boolean.TRUE.equals(hidden); }

    /** Whole hours until this invite expires (rounded); 0 once past. For the
     *  sender's list — a live pending invite shows "expires in about N hours". */
    public long getHoursUntilExpiry() {
        if (expiresAt == null) return 0;
        long mins = java.time.Duration.between(java.time.Instant.now(), expiresAt).toMinutes();
        return mins <= 0 ? 0 : Math.round(mins / 60.0);
    }

    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }

    public Instant getAcceptedAt() { return acceptedAt; }
    public void setAcceptedAt(Instant acceptedAt) { this.acceptedAt = acceptedAt; }

    public Instant getRejectedAt() { return rejectedAt; }
    public void setRejectedAt(Instant rejectedAt) { this.rejectedAt = rejectedAt; }

    public String getRejectionReason() { return rejectionReason; }
    public void setRejectionReason(String rejectionReason) { this.rejectionReason = rejectionReason; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }

    public String getToken() { return token; }
    public void setToken(String token) { this.token = token; }

    public String getItemDescription() { return itemDescription; }
    public void setItemDescription(String itemDescription) { this.itemDescription = itemDescription; }

    public DeliveryMode getDeliveryMode() { return deliveryMode; }
    public void setDeliveryMode(DeliveryMode deliveryMode) { this.deliveryMode = deliveryMode; }

    public LocalDate getDeliveryDeadline() { return deliveryDeadline; }
    public void setDeliveryDeadline(LocalDate deliveryDeadline) { this.deliveryDeadline = deliveryDeadline; }

    public String getDeliveryAddress() { return deliveryAddress; }
    public void setDeliveryAddress(String deliveryAddress) { this.deliveryAddress = deliveryAddress; }

    public PickupType getPickupType() { return pickupType; }
    public void setPickupType(PickupType pickupType) { this.pickupType = pickupType; }

    public String getPickupLocation() { return pickupLocation; }
    public void setPickupLocation(String pickupLocation) { this.pickupLocation = pickupLocation; }
}