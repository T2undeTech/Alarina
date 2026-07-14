package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.ModerationEvent;
import com.alarina.model.entity.User;
import com.alarina.model.enums.ModerationActionType;
import com.alarina.repository.ModerationEventRepository;
import com.alarina.repository.UserRepository;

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
 * <p>Source-of-truth split (important):
 * <ul>
 *   <li>The users-row timestamps (restrictedUntil / suspendedUntil / enabled)
 *       are the SINGLE SOURCE for current state. currentlyBlockedReason derives
 *       from them and never replays the events log.</li>
 *   <li>moderation_events is the append-only, write-once history. Every action
 *       updates the users timestamp AND appends one event in the SAME
 *       transaction, so live-state and history can never diverge.</li>
 *   <li>Deactivate reuses enabled=false (the existing login gate) and never
 *       touches the erase/anonymize path.</li>
 * </ul>
 *
 * All actions are admin-only and require a reason (except the lifts).
 */
@Service
public class ModerationService {

    private final UserRepository userRepository;
    private final ModerationEventRepository moderationEventRepository;
    private final NotificationService notificationService;

    public ModerationService(UserRepository userRepository,
                             ModerationEventRepository moderationEventRepository,
                             NotificationService notificationService) {
        this.userRepository = userRepository;
        this.moderationEventRepository = moderationEventRepository;
        this.notificationService = notificationService;
    }

    // ── Shared eligibility (single source of truth = users-row timestamps) ──

    /**
     * Why this user is currently blocked from creating or accepting a NEW
     * transaction, or null if not blocked. The ONE predicate used by the
     * transaction gates (buyer@create, invited-seller@create, seller@accept)
     * and by render-time button checks, so enforcement and UI can't drift.
     * Derives "current" from the users-row fields vs now — a passed deadline no
     * longer blocks. Reads live state only; never the events log.
     */
    public String currentlyBlockedReason(User user) {
        Instant now = Instant.now();
        if (!user.isEnabled()) {
            return "This account is deactivated.";
        }
        if (user.getSuspendedUntil() != null && user.getSuspendedUntil().isAfter(now)) {
            return "This account is suspended until " + formatWat(user.getSuspendedUntil()) + " (WAT).";
        }
        if (user.getRestrictedUntil() != null && user.getRestrictedUntil().isAfter(now)) {
            return "This account is restricted from starting or accepting new "
                    + "transactions until " + formatWat(user.getRestrictedUntil()) + " (WAT).";
        }
        return null;
    }

    /** Convenience boolean over currentlyBlockedReason. */
    public boolean isBlockedFromNewTransactions(User user) {
        return currentlyBlockedReason(user) != null;
    }

    // ── Warn ────────────────────────────────────────────────────────────

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User warnUser(Long userId, User admin, String reason) {
        String r = requireReason(reason, "warning");
        User user = loadUser(userId);
        record(user, admin, ModerationActionType.WARN, r, null);
        notificationService.createInAppNotification(user,
                "You have received a warning",
                "An administrator has issued a warning on your account. Reason: " + r
                        + ". Repeated violations may lead to restriction, suspension, "
                        + "or deactivation.");
        return user;
    }

    // ── Restrict ──────────────────────────────────────────────────────────

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User restrictUser(Long userId, User admin, Instant until, String reason) {
        String r = requireReason(reason, "restriction");
        requireFuture(until, "restriction");
        User user = loadUser(userId);
        user.setRestrictedUntil(until);
        user.setRestrictionReason(r);
        userRepository.save(user);
        record(user, admin, ModerationActionType.RESTRICT, r, until);
        notificationService.createInAppNotification(user,
                "Your account has been restricted",
                "You cannot start or accept new transactions until " + formatWat(until)
                        + " (WAT). Your existing transactions are not affected. Reason: " + r + ".");
        return user;
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User liftRestriction(Long userId, User admin) {
        User user = loadUser(userId);
        if (user.getRestrictedUntil() == null) {
            throw new InvalidStateException("This user is not restricted.");
        }
        user.setRestrictedUntil(null);
        user.setRestrictionReason(null);
        userRepository.save(user);
        record(user, admin, ModerationActionType.RESTRICTION_LIFTED, null, null);
        notificationService.createInAppNotification(user,
                "Your restriction has been lifted",
                "You can start and accept new transactions again.");
        return user;
    }

    // ── Suspend ───────────────────────────────────────────────────────────

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User suspendUser(Long userId, User admin, Instant until, String reason) {
        String r = requireReason(reason, "suspension");
        requireFuture(until, "suspension");
        User user = loadUser(userId);
        user.setSuspendedUntil(until);
        user.setSuspensionReason(r);
        userRepository.save(user);
        record(user, admin, ModerationActionType.SUSPEND, r, until);
        notificationService.createInAppNotification(user,
                "Your account has been suspended",
                "Your account is suspended until " + formatWat(until) + " (WAT). You can sign in "
                        + "to view this notice but cannot transact until it lifts. Reason: " + r + ".");
        return user;
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User liftSuspension(Long userId, User admin) {
        User user = loadUser(userId);
        if (user.getSuspendedUntil() == null) {
            throw new InvalidStateException("This user is not suspended.");
        }
        user.setSuspendedUntil(null);
        user.setSuspensionReason(null);
        userRepository.save(user);
        record(user, admin, ModerationActionType.SUSPENSION_LIFTED, null, null);
        notificationService.createInAppNotification(user,
                "Your suspension has been lifted",
                "Your account is fully active again.");
        return user;
    }

    // ── Deactivate ────────────────────────────────────────────────────────

    /**
     * Deactivate indefinitely: enabled=false, so the existing login gate blocks
     * sign-in. Does NOT anonymize (separate from eraseUserData). The reason is
     * preserved durably in moderation_events (the user can't be notified in-app
     * once disabled, so the event row is the record).
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User deactivateUser(Long userId, User admin, String reason) {
        String r = requireReason(reason, "deactivation");
        User user = loadUser(userId);
        if (!user.isEnabled()) {
            throw new InvalidStateException("This account is already deactivated.");
        }
        user.setEnabled(false);
        userRepository.save(user);
        record(user, admin, ModerationActionType.DEACTIVATE, r, null);
        return user;
    }

    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public User reactivateUser(Long userId, User admin) {
        User user = loadUser(userId);
        if (user.isEnabled()) {
            throw new InvalidStateException("This account is already active.");
        }
        user.setEnabled(true);
        userRepository.save(user);
        record(user, admin, ModerationActionType.REACTIVATE, null, null);
        notificationService.createInAppNotification(user,
                "Your account has been reactivated",
                "Your account is active again. Welcome back.");
        return user;
    }

    // ── History ───────────────────────────────────────────────────────────

    @Transactional(readOnly = true)
    public List<ModerationEvent> historyFor(Long userId) {
        return moderationEventRepository.findByUserOrderByCreatedAtDesc(loadUser(userId));
    }

    // ── System-invoked actions (no admin behind them) ─────────────────────

    /**
     * A warning issued automatically by a system rule, not by an admin.
     *
     * <p>Deliberately NOT @PreAuthorize-guarded: the caller here is the system
     * acting on its own rules, triggered by an ordinary user's action (e.g.
     * cancelling too often), so there is no admin in the security context to
     * satisfy a hasRole('ADMIN') check. The event is recorded with a NULL
     * issuer and the history renders it as "Automatic (system rule)" — we never
     * credit a human with a decision no human made.
     *
     * <p>Package-private would be safer still, but the caller lives in another
     * package (TransactionService), so it is public and its javadoc is the
     * guard: do not call this from a controller.
     */
    @Transactional
    public User systemWarnUser(User user, String reason) {
        String r = requireReason(reason, "warning");
        record(user, null, ModerationActionType.WARN, r, null);
        notificationService.createInAppNotification(user,
                "You have received an automatic warning",
                "Our systems flagged unusual activity on your account. Reason: " + r
                        + ". If this continues, your account may be temporarily "
                        + "restricted from starting new transactions.");
        return user;
    }

    /**
     * A restriction applied automatically by a system rule. Same reasoning as
     * systemWarnUser: no admin, null issuer, rendered as automatic. The
     * restriction itself is enforced by exactly the same gates and banner as an
     * admin-issued one — only the issuer differs.
     */
    @Transactional
    public User systemRestrictUser(User user, Instant until, String reason) {
        String r = requireReason(reason, "restriction");
        requireFuture(until, "restriction");
        user.setRestrictedUntil(until);
        user.setRestrictionReason(r);
        userRepository.save(user);
        record(user, null, ModerationActionType.RESTRICT, r, until);
        notificationService.createInAppNotification(user,
                "Your account has been automatically restricted",
                "You cannot start or accept new transactions until " + formatWat(until)
                        + " (WAT). Your existing transactions are not affected. Reason: "
                        + r + ".");
        return user;
    }

    // ── Internals ─────────────────────────────────────────────────────────

    /**
     * Append one moderation event. The issuer may be NULL for system-invoked
     * actions. Called inside each action's transaction, AFTER the users-row
     * update, so the timestamp write and the history append commit together (or
     * roll back together) — the log can't diverge from live state.
     */
    private void record(User user, User admin, ModerationActionType type,
                        String reason, Instant effectiveUntil) {
        ModerationEvent event = new ModerationEvent();
        event.setUser(user);
        event.setIssuedBy(admin);
        event.setActionType(type);
        event.setReason(reason);
        event.setEffectiveUntil(effectiveUntil);
        moderationEventRepository.save(event);
    }

    private String requireReason(String reason, String label) {
        if (reason == null || reason.isBlank()) {
            throw new EntityValidationException("A " + label + " reason is required.");
        }
        return reason.trim();
    }

    private void requireFuture(Instant until, String label) {
        if (until == null || !until.isAfter(Instant.now())) {
            throw new EntityValidationException(
                    "The " + label + " end time must be in the future.");
        }
    }

    private User loadUser(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException("User not found: " + userId));
    }

    /**
     * Format an Instant as a readable WAT (Africa/Lagos) string for user-facing
     * messages — e.g. "18 Jul 2026, 01:28" — instead of the raw ISO Instant
     * (2026-07-18T00:28:00Z), which is UTC and hard to read.
     */
    private static String formatWat(java.time.Instant instant) {
        return java.time.format.DateTimeFormatter
                .ofPattern("dd MMM yyyy, HH:mm")
                .withZone(java.time.ZoneId.of("Africa/Lagos"))
                .format(instant);
    }
}