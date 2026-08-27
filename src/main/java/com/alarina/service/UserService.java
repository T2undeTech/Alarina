package com.alarina.service;

import com.alarina.controller.dto.RegisterRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import com.alarina.util.PhoneNumberCanonicalizer;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final NotificationService notificationService;
    private final AuditService auditService;

    public UserService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       NotificationService notificationService,
                       AuditService auditService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.notificationService = notificationService;
        this.auditService = auditService;
    }

    @Transactional(rollbackFor = Exception.class)
    public User register(RegisterRequest request) {
        String email = request.email().trim().toLowerCase();

        // Guard 1: email must be unique
        if (userRepository.existsByEmail(email)) {
            throw new EntityValidationException(
                    "An account with email " + email + " already exists.");
        }

        // Guard 2: phone number must be unique (same rule as email — a phone
        // number identifies exactly one account, enforced by uk_users_phone).
        // Canonicalise to E.164 first, so the uniqueness check compares real
        // numbers, not typed formats: 08012345678 and +2348012345678 are one
        // number. canonicalizeOrThrow rejects anything that isn't a valid
        // Nigerian phone (field "phoneNumber", rendered under the input).
        String phone = PhoneNumberCanonicalizer.canonicalizeOrThrow(request.phoneNumber());
        if (userRepository.existsByPhoneNumber(phone)) {
            throw new EntityValidationException(
                    "An account with phone number " + phone + " already exists.");
        }

        // Guard 3: admin role cannot be self-registered (must be seeded or admin-created)
        if (request.role() == UserRole.ADMIN) {
            throw new EntityValidationException(
                    "Admin accounts cannot be created through the registration endpoint.");
        }

        User user = new User();
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setFullName(request.fullName().trim());
        user.setPhoneNumber(phone);
        user.setRole(request.role());
        user.setKycStatus(KycStatus.NOT_SUBMITTED);
        user.setEnabled(true);
        user.setUnpaidFeeCount(0);
        // createdAt / updatedAt set by User.@PrePersist

        User saved = userRepository.save(user);

        // Welcome notification — in-app only (no email until SMTP is configured)
        notificationService.createInAppNotification(
                saved,
                "Welcome to Alarina",
                "Hi " + saved.getFullName() + ", your account has been created. "
                        + "Please complete your KYC verification to unlock full features."
        );

        return saved;
    }

    public User findByEmail(String email) {
        return userRepository.findByEmail(email.trim().toLowerCase())
                .orElseThrow(() -> new EntityValidationException(
                        "User not found with email: " + email));
    }

    public User findById(Long id) {
        return userRepository.findById(id)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found with id: " + id));
    }

    // ── Self-service account management (the caller's own account) ─────────

    /**
     * Update the caller's own profile fields: full name and phone number.
     * These are the only editable identity fields in v1. Email changes go
     * through changeOwnEmail (it's the login identifier, so it needs its own
     * uniqueness check), and role / KYC / moderation state are never
     * self-editable.
     */
    @Transactional(rollbackFor = Exception.class)
    public User updateOwnProfile(Long userId, String fullName, String phoneNumber) {
        User user = findById(userId);

        if (fullName == null || fullName.isBlank()) {
            throw new EntityValidationException("Please enter your full name.");
        }
        if (phoneNumber == null || phoneNumber.isBlank()) {
            throw new EntityValidationException("Please enter your phone number.");
        }

        // Phone must stay unique on edit — but exclude the caller's own current
        // number, or an ordinary save with an unchanged phone would be wrongly
        // rejected as a duplicate of the caller's own row. Only a CHANGE to a
        // number already held by another account is blocked. Canonicalise to
        // E.164 first, so both the self-exclusion check and the stored value are
        // the real number, not a typed format — the caller's stored number is
        // already canonical, so an unchanged number compares equal and passes.
        String canonicalPhone = PhoneNumberCanonicalizer.canonicalizeOrThrow(phoneNumber);
        if (!canonicalPhone.equals(user.getPhoneNumber())
                && userRepository.existsByPhoneNumber(canonicalPhone)) {
            throw new EntityValidationException(
                    "An account with phone number " + canonicalPhone + " already exists.");
        }
        user.setFullName(fullName.trim());
        user.setPhoneNumber(canonicalPhone);
        return userRepository.save(user);
    }

    /**
     * Change the caller's own password. Verifies the current password against
     * the stored BCrypt hash before setting the new one, so knowing the current
     * password is required — a hijacked session alone can't change it. The new
     * password and its confirmation must match, and it must differ from the old.
     */
    @Transactional(rollbackFor = Exception.class)
    public void changeOwnPassword(Long userId, String currentPassword,
                                  String newPassword, String confirmPassword,
                                  String clientIp) {
        User user = findById(userId);

        if (currentPassword == null
                || !passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            auditService.recordVerificationFailure(user,
                    "current-password check while changing password",
                    null, clientIp);
            throw new EntityValidationException("Your current password is incorrect.");
        }
        java.util.List<String> pwViolations =
                com.alarina.validation.PasswordPolicy.validate(newPassword);
        if (!pwViolations.isEmpty()) {
            throw new EntityValidationException(pwViolations.get(0));
        }
        if (!newPassword.equals(confirmPassword)) {
            throw new EntityValidationException("The new password and confirmation do not match.");
        }
        if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
            throw new EntityValidationException("Your new password must be different from the current one.");
        }

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        Integer currentVersion = user.getTokenVersion();
        user.setTokenVersion((currentVersion == null ? 0 : currentVersion) + 1);
        userRepository.save(user);

        notificationService.createInAppNotification(user,
                "Your password was changed",
                "Your account password was just changed. If this wasn't you, contact "
                        + "support immediately.");
    }

    /**
     * Change the caller's own email (their login identifier). Requires the
     * current password as confirmation, and the new email must not already
     * belong to another account. Stored lower-cased and trimmed, matching how
     * registration normalises email.
     */
    @Transactional(rollbackFor = Exception.class)
    public User changeOwnEmail(Long userId, String newEmail, String currentPassword,
                               String clientIp) {
        User user = findById(userId);

        if (currentPassword == null
                || !passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
            auditService.recordVerificationFailure(user,
                    "current-password check while changing email",
                    null, clientIp);
            throw new EntityValidationException("Your current password is incorrect.");
        }
        if (newEmail == null || newEmail.isBlank()) {
            throw new EntityValidationException("Please enter a new email address.");
        }

        String normalised = newEmail.trim().toLowerCase();
        if (normalised.equals(user.getEmail())) {
            throw new EntityValidationException("That is already your email address.");
        }
        if (userRepository.existsByEmail(normalised)) {
            throw new EntityValidationException(
                    "An account with email " + normalised + " already exists.");
        }

        String oldEmail = user.getEmail();
        user.setEmail(normalised);
        User saved = userRepository.save(user);

        notificationService.createInAppNotification(saved,
                "Your email was changed",
                "Your account email was changed from " + oldEmail + " to " + normalised
                        + ". If this wasn't you, contact support immediately.");
        return saved;
    }
}