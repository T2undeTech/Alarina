package com.alarina.model.entity;

import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Convert;
import com.alarina.util.AesConverter;

import java.time.Instant;

/**
 * A user account in Alarina — a buyer, seller, or admin.
 *
 * <p>KYC fields are stored inline on this table (decision: a user has
 * exactly one KYC state, 1:1, with no independent history requirement).
 *
 * <p>Sensitive identity fields (bvn, nin) are stored as plain columns for
 * now. In Phase 4.5 they will be wrapped with an AES-256 JPA converter so
 * they are encrypted at rest. We are intentionally NOT encrypting them yet
 * — one concern at a time.
 */
@Entity
@Table(name = "users")
public class User {

    // ── IDENTITY ─────────────────────────────────────────────────────────

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    // ── AUTHENTICATION ───────────────────────────────────────────────────

    /** Login identifier. Unique across all users. */
    @Column(nullable = false, unique = true, length = 255)
    private String email;

    /** BCrypt-hashed password. Never store plaintext. Hashing added in 4.2. */
    @Column(nullable = false, length = 255)
    private String passwordHash;

    // ── PROFILE ──────────────────────────────────────────────────────────

    @Column(nullable = false, length = 150)
    private String fullName;

    /**
     * Nigerian phone number, e.g. +2348012345678. Unique across all users,
     * the same as email — a phone number identifies exactly one account.
     * The invite flow already resolves recipients by phone (InviteService
     * findByPhoneNumber); this constraint turns that one-user resolution
     * from a data-dependent assumption into a database guarantee.
     */
    @Column(nullable = false, unique = true, length = 20)
    private String phoneNumber;

    /** The user's single role. Stored as a string, not an ordinal. */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserRole role;

    // ── KYC (inline, 1:1 with the user) ──────────────────────────────────

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private KycStatus kycStatus;

    /** Bank Verification Number. Nullable until submitted. Encrypted in 4.5. */
    @Convert(converter = AesConverter.class)
    @Column(name = "bvn", length = 255)  // length expanded for ciphertext
    private String bvn;

    /** National Identification Number. Nullable until submitted. Encrypted in 4.5. */
    @Convert(converter = AesConverter.class)
    @Column(name = "nin", length = 255)  // length expanded for ciphertext
    private String nin;

    /** When KYC reached VERIFIED. Null until verified. */
    private Instant kycVerifiedAt;

    // ── ACCOUNT STATE ────────────────────────────────────────────────────

    /** A soft on/off switch for the account. Disabled users cannot log in. */
    @Column(nullable = false)
    private boolean enabled;

    /** Count of unpaid platform fees — drives the soft-block rule. */
    @Column(nullable = false)
    private int unpaidFeeCount;

    /**
     * Moderation — suspension. When set and in the future, the user is
     * temporarily suspended: they can still log in to see the notice, but
     * cannot create or accept transactions. Null means not suspended. Whether a
     * user is CURRENTLY suspended is derived from this vs now (never stored as a
     * separate boolean). Nullable for ddl-auto=update against existing rows.
     */
    @Column
    private Instant suspendedUntil;

    /** Why the user was suspended — shown in their suspension notice. */
    @Column(columnDefinition = "TEXT")
    private String suspensionReason;

    /**
     * Moderation — restriction. When set and in the future, the user is
     * restricted from creating and accepting NEW transactions; existing
     * transactions continue normally. Null means not restricted. Currently-
     * restricted is derived from this vs now, never stored separately.
     */
    @Column
    private Instant restrictedUntil;

    /** Why the user was restricted — shown to them and in admin history. */
    @Column(columnDefinition = "TEXT")
    private String restrictionReason;

    /**
     * Token-version counter for session revocation. Stamped into every JWT
     * at login and compared on each request; incremented on password change
     * so previously issued tokens (which carry the old value) stop matching.
     * Nullable: rows predating this column read as null, which the token
     * check treats as 0, so existing sessions survive the migration.
     */
    @Column
    private Integer tokenVersion;

    // ── SELLER-SEARCH ABUSE GUARD (wrong-attempt lockout) ─────────────────

    /**
     * Seller-search abuse counter: how many well-formed identifier searches in
     * the current window resolved to no eligible seller. Malformed input does
     * not count. A successful find resets it to 0. At 10 it trips a 24h block
     * (see sellerSearchBlockedUntil) and resets. Nullable: rows predating this
     * column read as null, which the limiter treats as 0 (same null-means-zero
     * convention as tokenVersion).
     */
    @Column(name = "seller_search_wrong_count")
    private Integer sellerSearchWrongCount;

    /**
     * When the current seller-search block lifts, or null if not blocked. Set to
     * now+24h when the wrong-count hits 10; while this is in the future the buyer
     * cannot run a seller search (other actions, including sending an invite, are
     * unaffected). Currently-blocked is derived from this vs now — a passed
     * deadline no longer blocks — exactly like the moderation timestamps.
     * Nullable for ddl-auto=update.
     */
    @Column(name = "seller_search_blocked_until")
    private Instant sellerSearchBlockedUntil;

    // ── PAYOUT (seller bank account → Paystack transfer recipient) ────────

    /**
     * The seller's bank account number for payouts. Encrypted at rest with the
     * AES converter, exactly like bvn/nin (house pattern: sensitive numbers are
     * ciphertext in the DB). Nullable until the seller sets up payout. Buyers
     * never set this. Displayed masked to the last 4 digits.
     */
    @Convert(converter = AesConverter.class)
    @Column(name = "bank_account_number", length = 255)  // length expanded for ciphertext
    private String bankAccountNumber;

    /**
     * The seller's bank code (Paystack's numeric bank identifier, e.g. "058" for
     * GTBank). A public identifier, stored plaintext. Nullable until setup.
     */
    @Column(name = "bank_code", length = 20)
    private String bankCode;

    /**
     * The account name Paystack resolved for the account number + bank. Stored
     * plaintext (it is what the seller confirmed, shown back to them). Nullable
     * until setup.
     */
    @Column(name = "bank_account_name", length = 150)
    private String bankAccountName;

    /**
     * The Paystack transfer-recipient code (e.g. "RCP_xxxx") created from the
     * verified bank account. This is the handle payouts transfer to. A public
     * handle, stored plaintext. Null until the seller has completed bank setup —
     * payout is gated on this being present. Nullable for ddl-auto=update.
     */
    @Column(name = "paystack_recipient_code", length = 100)
    private String paystackRecipientCode;

    // ── AUDIT TIMESTAMPS ─────────────────────────────────────────────────

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    // ── JPA LIFECYCLE CALLBACKS ──────────────────────────────────────────

    /**
     * Runs automatically just before this row is first INSERTed.
     * Sets creation/update timestamps and safe defaults so that callers
     * never have to remember to initialise them.
     */
    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        if (this.kycStatus == null) {
            this.kycStatus = KycStatus.NOT_SUBMITTED;
        }
        // 'enabled' defaults to false (Java boolean default); new accounts
        // are explicitly enabled by the registration service in Phase 4.3.
    }

    /**
     * Runs automatically just before this row is UPDATEd.
     * Keeps updatedAt honest without callers having to set it.
     */
    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
    }

    // ── GETTERS AND SETTERS ──────────────────────────────────────────────
    // JPA requires a no-arg constructor (implicit here) and accessors.
    // We write them explicitly rather than using Lombok @Data because
    // explicit accessors are easier to debug and step through while
    // learning. Lombok can be introduced later if desired.

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }

    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }

    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }

    public String getFullName() { return fullName; }
    public void setFullName(String fullName) { this.fullName = fullName; }

    public String getPhoneNumber() { return phoneNumber; }
    public void setPhoneNumber(String phoneNumber) { this.phoneNumber = phoneNumber; }

    public UserRole getRole() { return role; }
    public void setRole(UserRole role) { this.role = role; }

    public KycStatus getKycStatus() { return kycStatus; }
    public void setKycStatus(KycStatus kycStatus) { this.kycStatus = kycStatus; }

    public String getBvn() { return bvn; }
    public void setBvn(String bvn) { this.bvn = bvn; }

    public String getNin() { return nin; }
    public void setNin(String nin) { this.nin = nin; }

    public Instant getKycVerifiedAt() { return kycVerifiedAt; }
    public void setKycVerifiedAt(Instant kycVerifiedAt) { this.kycVerifiedAt = kycVerifiedAt; }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public int getUnpaidFeeCount() { return unpaidFeeCount; }
    public void setUnpaidFeeCount(int unpaidFeeCount) { this.unpaidFeeCount = unpaidFeeCount; }

    public Instant getSuspendedUntil() { return suspendedUntil; }
    public void setSuspendedUntil(Instant suspendedUntil) { this.suspendedUntil = suspendedUntil; }

    public String getSuspensionReason() { return suspensionReason; }
    public void setSuspensionReason(String suspensionReason) { this.suspensionReason = suspensionReason; }

    public Instant getRestrictedUntil() { return restrictedUntil; }
    public void setRestrictedUntil(Instant restrictedUntil) { this.restrictedUntil = restrictedUntil; }

    public String getRestrictionReason() { return restrictionReason; }
    public void setRestrictionReason(String restrictionReason) { this.restrictionReason = restrictionReason; }

    public Integer getTokenVersion() { return tokenVersion; }
    public void setTokenVersion(Integer tokenVersion) { this.tokenVersion = tokenVersion; }

    public Integer getSellerSearchWrongCount() { return sellerSearchWrongCount; }
    public void setSellerSearchWrongCount(Integer sellerSearchWrongCount) { this.sellerSearchWrongCount = sellerSearchWrongCount; }

    public Instant getSellerSearchBlockedUntil() { return sellerSearchBlockedUntil; }
    public void setSellerSearchBlockedUntil(Instant sellerSearchBlockedUntil) { this.sellerSearchBlockedUntil = sellerSearchBlockedUntil; }

    public String getBankAccountNumber() { return bankAccountNumber; }
    public void setBankAccountNumber(String bankAccountNumber) { this.bankAccountNumber = bankAccountNumber; }

    public String getBankCode() { return bankCode; }
    public void setBankCode(String bankCode) { this.bankCode = bankCode; }

    public String getBankAccountName() { return bankAccountName; }
    public void setBankAccountName(String bankAccountName) { this.bankAccountName = bankAccountName; }

    public String getPaystackRecipientCode() { return paystackRecipientCode; }
    public void setPaystackRecipientCode(String paystackRecipientCode) { this.paystackRecipientCode = paystackRecipientCode; }

    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}