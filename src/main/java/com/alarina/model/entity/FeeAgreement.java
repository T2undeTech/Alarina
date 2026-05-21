package com.alarina.model.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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
 * Stores the explicit fee-disclosure consent record for a transaction.
 *
 * <p>Created at transaction creation time with buyerConsented=true
 * (buyer agreed by submitting the create form). sellerConsented flips
 * true when the seller accepts the transaction. Both must be true
 * before the transaction is allowed to proceed to payment.
 *
 * <p>This sits alongside the existing TransactionFee record — they
 * track different concerns: TransactionFee is the per-payer
 * collection ledger ("did each side actually pay their fee?"), while
 * FeeAgreement is the consent audit trail ("did both sides see and
 * agree to the breakdown before the transaction was created?").
 */
@Entity
@Table(name = "fee_agreements")
public class FeeAgreement {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** One-to-one with Transaction. UNIQUE constraint guarantees one agreement per tx. */
    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "transaction_id", nullable = false, unique = true)
    private Transaction transaction;

    /** Buyer's half of the platform fee. */
    @Column(name = "buyer_fee", nullable = false, precision = 15, scale = 2)
    private BigDecimal buyerFee;

    /** Seller's half of the platform fee. */
    @Column(name = "seller_fee", nullable = false, precision = 15, scale = 2)
    private BigDecimal sellerFee;

    /** Net amount the seller will actually receive (agreedAmount - sellerFee). */
    @Column(name = "seller_net_amount", nullable = false, precision = 15, scale = 2)
    private BigDecimal sellerNetAmount;

    /** True once the buyer has consented (implicit at tx creation). */
    @Column(name = "buyer_consented", nullable = false)
    private boolean buyerConsented;

    /** True once the seller has consented (set when seller accepts the tx). */
    @Column(name = "seller_consented", nullable = false)
    private boolean sellerConsented;

    /** Policy version in force at consent time — links to fee policy at this point in history. */
    @Column(name = "policy_version", nullable = false, length = 20)
    private String policyVersion;

    @Column(name = "buyer_consented_at")
    private Instant buyerConsentedAt;

    @Column(name = "seller_consented_at")
    private Instant sellerConsentedAt;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.policyVersion == null) {
            this.policyVersion = "v1.0";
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

    public BigDecimal getBuyerFee() { return buyerFee; }
    public void setBuyerFee(BigDecimal buyerFee) { this.buyerFee = buyerFee; }

    public BigDecimal getSellerFee() { return sellerFee; }
    public void setSellerFee(BigDecimal sellerFee) { this.sellerFee = sellerFee; }

    public BigDecimal getSellerNetAmount() { return sellerNetAmount; }
    public void setSellerNetAmount(BigDecimal sellerNetAmount) { this.sellerNetAmount = sellerNetAmount; }

    public boolean isBuyerConsented() { return buyerConsented; }
    public void setBuyerConsented(boolean buyerConsented) { this.buyerConsented = buyerConsented; }

    public boolean isSellerConsented() { return sellerConsented; }
    public void setSellerConsented(boolean sellerConsented) { this.sellerConsented = sellerConsented; }

    public String getPolicyVersion() { return policyVersion; }
    public void setPolicyVersion(String policyVersion) { this.policyVersion = policyVersion; }

    public Instant getBuyerConsentedAt() { return buyerConsentedAt; }
    public void setBuyerConsentedAt(Instant buyerConsentedAt) { this.buyerConsentedAt = buyerConsentedAt; }

    public Instant getSellerConsentedAt() { return sellerConsentedAt; }
    public void setSellerConsentedAt(Instant sellerConsentedAt) { this.sellerConsentedAt = sellerConsentedAt; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}