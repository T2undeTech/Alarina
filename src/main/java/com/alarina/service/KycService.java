package com.alarina.service;

import com.alarina.controller.dto.KycSubmitRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.repository.UserRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KycService {

    private final UserRepository userRepository;
    private final NotificationService notificationService;

    public KycService(UserRepository userRepository, NotificationService notificationService) {
        this.userRepository = userRepository;
        this.notificationService = notificationService;
    }

    /**
     * The authenticated user submits their own KYC details. Allowed only
     * from NOT_SUBMITTED or REJECTED states (resubmission after rejection).
     */
    @Transactional(rollbackFor = Exception.class)
    public User submit(User submitter, KycSubmitRequest request) {
        // Re-fetch by ID to get a managed entity with current state.
        User user = userRepository.findById(submitter.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + submitter.getId()));

        // Guard: only NOT_SUBMITTED or REJECTED can submit
        if (user.getKycStatus() != KycStatus.NOT_SUBMITTED
                && user.getKycStatus() != KycStatus.REJECTED) {
            throw new InvalidStateException(
                    "KYC cannot be submitted from current state: " + user.getKycStatus());
        }

        user.setBvn(request.bvn());
        user.setNin(request.nin());
        user.setKycStatus(KycStatus.PENDING);
        // updatedAt set by User.@PreUpdate
        User saved = userRepository.save(user);

        notificationService.createInAppNotification(
                saved,
                "KYC Submitted",
                "Your KYC details have been received and are pending admin review.");

        return saved;
    }

    /**
     * Lists all users whose KYC is awaiting admin review.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public List<User> getPending() {
        return userRepository.findByKycStatus(KycStatus.PENDING);
    }

    /**
     * Loads a single user for admin KYC review. Returns the managed entity
     * with BVN/NIN decrypted by the AesConverter, so the reviewing admin can
     * verify the applicant's identity. ADMIN-only, mirroring the other
     * review operations.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public User getForReview(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + userId));
    }

    /**
     * Admin approves a pending KYC submission.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(rollbackFor = Exception.class)
    public User approve(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + userId));

        if (user.getKycStatus() != KycStatus.PENDING) {
            throw new InvalidStateException(
                    "KYC can only be approved from PENDING state. Current: "
                            + user.getKycStatus());
        }

        user.setKycStatus(KycStatus.VERIFIED);
        user.setKycVerifiedAt(Instant.now());
        User saved = userRepository.save(user);

        notificationService.createInAppNotification(
                saved,
                "KYC Approved",
                "Your KYC has been verified. You now have full platform access.");

        return saved;
    }

    /**
     * Admin rejects a pending KYC submission. BVN/NIN are retained so the
     * user can review and correct before resubmitting.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(rollbackFor = Exception.class)
    public User reject(Long userId, String reason) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + userId));

        if (user.getKycStatus() != KycStatus.PENDING) {
            throw new InvalidStateException(
                    "KYC can only be rejected from PENDING state. Current: "
                            + user.getKycStatus());
        }

        user.setKycStatus(KycStatus.REJECTED);
        User saved = userRepository.save(user);

        StringBuilder body = new StringBuilder("Your KYC submission has been rejected.");
        if (reason != null && !reason.isBlank()) {
            body.append(" Reason: ").append(reason);
        }
        body.append(" You may correct your details and resubmit.");

        notificationService.createInAppNotification(
                saved,
                "KYC Rejected",
                body.toString());

        return saved;
    }
}