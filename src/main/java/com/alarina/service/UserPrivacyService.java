package com.alarina.service;

import com.alarina.controller.dto.RedactedUserView;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Centralizes privacy concerns: PII masking for non-admin display,
 * the data-erasure workflow, and access policy helpers consulted by
 * other services.
 *
 * <p>This service does NOT perform encryption — column-level encryption
 * of BVN/NIN at rest is a JPA concern handled by AesConverter in
 * Section 4.5. Masking and encryption are complementary: encryption
 * protects data at rest in the database, masking protects it on the
 * wire when it leaves the application.</p>
 */
@Service
public class UserPrivacyService {

    private static final Logger log = LoggerFactory.getLogger(UserPrivacyService.class);

    private final UserRepository userRepository;

    public UserPrivacyService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    // ── Masking helpers ─────────────────────────────────────────────────

    /**
     * Mask a BVN. Shows only the last 4 digits.
     * Example: "12345678901" -> "*******8901"
     */
    public String redactBvn(String bvn) {
        if (bvn == null) return null;
        if (bvn.length() < 4) return "*".repeat(bvn.length());
        return "*".repeat(bvn.length() - 4) + bvn.substring(bvn.length() - 4);
    }

    /**
     * Mask a NIN. Shows only the last 4 digits.
     * Example: "98765432109" -> "*******2109"
     */
    public String redactNin(String nin) {
        if (nin == null) return null;
        if (nin.length() < 4) return "*".repeat(nin.length());
        return "*".repeat(nin.length() - 4) + nin.substring(nin.length() - 4);
    }

    /**
     * Mask an email. Local part: first char + asterisks + last char.
     * Domain is left intact (it's not generally considered PII).
     * Example: "alice@example.com" -> "a***e@example.com"
     */
    public String redactEmail(String email) {
        if (email == null) return null;
        int at = email.indexOf('@');
        if (at <= 0) return "***";
        String local = email.substring(0, at);
        String domain = email.substring(at);
        if (local.length() <= 2) {
            return local.charAt(0) + "***" + domain;
        }
        return local.charAt(0) + "***" + local.charAt(local.length() - 1) + domain;
    }

    /**
     * Mask a phone number. Shows first 4 and last 4 characters.
     * Example: "+2348011112222" -> "+234******2222"
     */
    public String redactPhone(String phone) {
        if (phone == null) return null;
        if (phone.length() <= 8) return "*".repeat(phone.length());
        return phone.substring(0, 4)
                + "*".repeat(phone.length() - 8)
                + phone.substring(phone.length() - 4);
    }

    /**
     * Mask a full name. Shows the initial of each word.
     * Example: "Alice Buyer" -> "A. B."
     */
    public String redactFullName(String fullName) {
        if (fullName == null || fullName.isBlank()) return "***";
        StringBuilder sb = new StringBuilder();
        for (String word : fullName.trim().split("\\s+")) {
            if (word.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(word.charAt(0)).append('.');
        }
        return sb.toString();
    }

    // ── Composite view ──────────────────────────────────────────────────

    /**
     * Build a non-admin-facing view of a user. All PII fields are masked;
     * BVN, NIN, password hash, and kycVerifiedAt are omitted entirely.
     */
    public RedactedUserView toRedactedView(User user) {
        return new RedactedUserView(
                user.getId(),
                redactEmail(user.getEmail()),
                redactFullName(user.getFullName()),
                redactPhone(user.getPhoneNumber()),
                user.getRole().name(),
                user.getKycStatus().name(),
                user.isEnabled()
        );
    }

    // ── Access policy ───────────────────────────────────────────────────

    /**
     * Whether a viewer may see the subject's unmasked sensitive data.
     * True if the viewer IS the subject (self-view) or if the viewer is
     * an admin. Other services should call this before exposing BVN, NIN,
     * raw email, or other PII to a request.
     */
    public boolean canViewSensitiveData(User viewer, User subject) {
        if (viewer == null || subject == null) return false;
        if (viewer.getRole() == UserRole.ADMIN) return true;
        return viewer.getId().equals(subject.getId());
    }

    // ── Erasure workflow ────────────────────────────────────────────────

    /**
     * Erase a user's personal data. Anonymizes email, fullName,
     * phoneNumber, BVN, and NIN; resets KYC status to NOT_SUBMITTED;
     * randomizes the password hash so the account can never authenticate;
     * sets enabled=false.
     *
     * <p>Does NOT delete the row, because user_id is referenced by
     * transactions, ratings, audit logs, and notifications. Hard delete
     * would break referential integrity and break the historical record
     * that other parties (admins, counterparties) may legitimately need.
     * Anonymization satisfies GDPR's right-to-erasure while preserving
     * the integrity of the platform's transaction history.</p>
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(rollbackFor = Exception.class)
    public User eraseUserData(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + userId));

        if (user.getRole() == UserRole.ADMIN) {
            throw new InvalidStateException(
                    "Admin accounts cannot be erased through this endpoint");
        }
        if (!user.isEnabled()) {
            throw new InvalidStateException(
                    "User is already erased / disabled");
        }

        user.setEmail("erased-" + user.getId() + "@alarina.local");
        user.setFullName("Erased User");
        // Per-user-unique placeholder (mirrors the id-based email tombstone above).
        // Starts "+0" - an impossible real country code - so it can never collide
        // with a genuine E.164 number, and the id keeps it unique across erasures
        // now that phone_number is unique (uk_users_phone). Fixed 14 chars; %013d
        // on a Long maxes at 19 digits (+ + 19 = 20), within the column's length.
        user.setPhoneNumber(String.format("+%013d", user.getId()));
        user.setBvn(null);
        user.setNin(null);
        user.setKycStatus(KycStatus.NOT_SUBMITTED);
        user.setKycVerifiedAt(null);
        user.setPasswordHash("ERASED-" + UUID.randomUUID());
        user.setEnabled(false);

        User erased = userRepository.save(user);
        log.info("Erased user data: userId={}", userId);
        return erased;
    }
}