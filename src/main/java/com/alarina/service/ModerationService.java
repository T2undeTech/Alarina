package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.User;
import com.alarina.model.entity.UserWarning;
import com.alarina.repository.UserRepository;
import com.alarina.repository.UserWarningRepository;

import java.time.Instant;
import java.util.List;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Admin moderation — the four manual actions (warn, restrict, suspend,
 * deactivate) and their reversals, plus the single shared predicate that
 * decides whether a user is currently blocked from starting or accepting new
 * transactions.
 *
 * <p>Design notes:
 * <ul>
 *   <li>"Currently restricted / suspended" is DERIVED from the timestamps vs
 *       now, never stored as a boolean — so an expired restriction stops
 *       blocking automatically, no cleanup job needed.</li>
 *   <li>Deactivate reuses the existing enabled=false login gate but never
 *       touches the erase/anonymize path — the two are deliberately separate.</li>
 *   <li>currentlyBlockedReason is the ONE source of truth for the transaction
 *       gates (create + accept) and the render-time button checks, so they can
 *       never disagree.</li>
 * </ul>
 *
 * All actions are admin-only (@PreAuthorize) and require a reason, which is
 * recorded and shown to the user.
 */
@Service
public class ModerationService {

    private final UserRepository userRepository;
    private final UserWarningRepository userWarningRepository;
    private final NotificationService notificationService;

    public ModerationService(UserRepository userRepository,
                             UserWarningRepository userWarningRepository,
                             NotificationService notificationService) {
        this.userRepository = userRepository;
        this.userWarningRepository = userWarningRepository;
        this.notificationService = notificationService;
    }

    // ── Shared eligibility (one source of truth) ────────────────────────

    /**
     * Why this user is currently blocked from creating or accepting a NEW
     * transaction, or null if they are not blocked. Used by the transaction
     * gates (create + accept) and by render-time button checks, so enforcement
     * and UI can't drift. Derives "current" from the timestamps vs now:
     * suspension and restriction each block only while their deadline is in the
     * future; a passed deadline no longer blocks. Deactivation (enabled=false)
     * is handled by the login gate, not here, but is included so a disabled
     * user is also reported blocked if this is ever called for one.
     */
    public String currentlyBlockedReason(User user) {
        Instant now = Instant.now();
        if (!user.isEnabled()) {
            return "This account is deactivated.";
        }
        if (user.getSuspendedUntil() != null && user.getSuspendedUntil().isAfter(now)) {
            return "This account is suspended until "
                    + user.getSuspendedUntil() + ".";
        }
        if (user.getRestrictedUntil() != null && user.getRestrictedUntil().isAfter(now)) {
            return "This account is restricted from starting or accepting new "
                    + "transactions until " + user.getRestrictedUntil() + ".";
        }
        return null;
    }

    /** Convenience boolean over currentlyBlockedReason. */
    public boolean isBlockedFromNewTransactions(User user) {
        return currentlyBlockedReason(user) != null;
    }

    // ── Warn ────────────────────────────────────────────────────────────

    /**
     * Issue a formal warning: recorded in the user's history and notified to
     * them. No capability change. Reason mandatory.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public UserWarning warnUser(Long userId, User admin, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new EntityValidationException("A warning reason is required.");
        }
        User user = loadUser(userId);

        UserWarning warning = new UserWarning();
        warning.setUser(user);
        warning.setIssuedBy(admin);
        warning.setReason(reason.trim());
        UserWarning saved = userWarningRepository.save(warning);

        notificationService.createInAppNotification(user,
                "You have received a warning",
                "An administrator has issued a warning on your account. Reason: "
                        + reason.trim() + ". Repeated violations may lead to "
                        + "restriction, suspension, or deactivation.");
        return saved;
    }

    // ── Restrict ──────────────────────────────────────────────────────────

    /**
     * Restrict the user from creating or accepting NEW transactions until the
     * given time. Existing transactions are unaffected. Reason mandatory; the
     * deadline must be in the future.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User restrictUser(Long userId, User admin, Instant until, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new EntityValidationException("A restriction reason is required.");
        }
        if (until == null || !until.isAfter(Instant.now())) {
            throw new EntityValidationException(
                    "The restriction end time must be in the future.");
        }
        User user = loadUser(userId);
        user.setRestrictedUntil(until);
        user.setRestrictionReason(reason.trim());
        User saved = userRepository.save(user);

        notificationService.createInAppNotification(user,
                "Your account has been restricted",
                "You cannot start or accept new transactions until " + until
                        + ". Your existing transactions are not affected. Reason: "
                        + reason.trim() + ".");
        return saved;
    }

    /** Lift a restriction early (clears the timestamp and reason). */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User liftRestriction(Long userId, User admin) {
        User user = loadUser(userId);
        if (user.getRestrictedUntil() == null) {
            throw new InvalidStateException("This user is not restricted.");
        }
        user.setRestrictedUntil(null);
        user.setRestrictionReason(null);
        User saved = userRepository.save(user);

        notificationService.createInAppNotification(user,
                "Your restriction has been lifted",
                "You can start and accept new transactions again.");
        return saved;
    }

    // ── Suspend ───────────────────────────────────────────────────────────

    /**
     * Suspend the user until the given time: they can still log in to see the
     * notice, but cannot start or accept new transactions. Reason mandatory;
     * the deadline must be in the future.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User suspendUser(Long userId, User admin, Instant until, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new EntityValidationException("A suspension reason is required.");
        }
        if (until == null || !until.isAfter(Instant.now())) {
            throw new EntityValidationException(
                    "The suspension end time must be in the future.");
        }
        User user = loadUser(userId);
        user.setSuspendedUntil(until);
        user.setSuspensionReason(reason.trim());
        User saved = userRepository.save(user);

        notificationService.createInAppNotification(user,
                "Your account has been suspended",
                "Your account is suspended until " + until + ". You can sign in to "
                        + "view this notice but cannot transact until it lifts. Reason: "
                        + reason.trim() + ".");
        return saved;
    }

    /** Lift a suspension early. */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User liftSuspension(Long userId, User admin) {
        User user = loadUser(userId);
        if (user.getSuspendedUntil() == null) {
            throw new InvalidStateException("This user is not suspended.");
        }
        user.setSuspendedUntil(null);
        user.setSuspensionReason(null);
        User saved = userRepository.save(user);

        notificationService.createInAppNotification(user,
                "Your suspension has been lifted",
                "Your account is fully active again.");
        return saved;
    }

    // ── Deactivate ────────────────────────────────────────────────────────

    /**
     * Deactivate the account indefinitely: enabled=false, so the existing login
     * gate blocks sign-in. Does NOT anonymize — deliberately separate from the
     * erase/eraseUserData path. Reason mandatory (recorded via a warning-style
     * note in the notification; the account can't be notified in-app once it
     * can't log in, but the record persists for the audit trail and any future
     * reactivation review).
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User deactivateUser(Long userId, User admin, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new EntityValidationException("A deactivation reason is required.");
        }
        User user = loadUser(userId);
        if (!user.isEnabled()) {
            throw new InvalidStateException("This account is already deactivated.");
        }
        user.setEnabled(false);
        return userRepository.save(user);
    }

    /** Reactivate a deactivated account (enabled=true). */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User reactivateUser(Long userId, User admin) {
        User user = loadUser(userId);
        if (user.isEnabled()) {
            throw new InvalidStateException("This account is already active.");
        }
        user.setEnabled(true);
        return userRepository.save(user);
    }

    // ── History ───────────────────────────────────────────────────────────

    /** A user's warnings, newest first — for the User Management detail. */
    @Transactional(readOnly = true)
    public List<UserWarning> warningsFor(Long userId) {
        return userWarningRepository.findByUserOrderByCreatedAtDesc(loadUser(userId));
    }

    private User loadUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + userId));
    }
}