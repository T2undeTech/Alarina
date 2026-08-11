package com.alarina.service;

import com.alarina.model.entity.AuditLog;
import com.alarina.model.entity.User;
import com.alarina.model.enums.AuditAction;
import com.alarina.repository.AuditLogRepository;
import com.alarina.repository.UserRepository;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * The single writer for the security audit log (audit_logs).
 *
 * <p>Scope: standalone security events that have no other durable record
 * in the system - logins, failed logins, privileged-account creation.
 * Business events (transactions, disputes, moderation, KYC) have their
 * own write-once homes and are never duplicated here - one fact, one
 * record.
 *
 * <p>Contract:
 * <ul>
 *   <li>NEVER throws. An audit miss must never break the operation being
 *       audited - a login must succeed even if this INSERT fails. On
 *       failure the event is written to the application log at ERROR
 *       with its key context, so the log file is the backup record.</li>
 *   <li>Not @Transactional. Every current call site (login handlers,
 *       startup seeder) runs outside any transaction, so the
 *       repository's own save transaction is the correct scope. This
 *       service is NOT for lockstep business auditing - an audit row
 *       that must roll back with a business action is a different
 *       contract and gets its own design if ever needed.</li>
 *   <li>Attacker-controlled inputs (User-Agent header, attempted email)
 *       are clamped to column size before saving, so oversized input
 *       cannot force the failure path.</li>
 *   <li>Secrets are never recorded. No method accepts a password or an
 *       entered code, so no call site can log one by mistake.</li>
 * </ul>
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);

    private static final int DESCRIPTION_MAX = 2000;
    private static final int TARGET_REFERENCE_MAX = 100;
    private static final int IP_MAX = 45;

    private final AuditLogRepository auditLogRepository;
    private final UserRepository userRepository;

    public AuditService(AuditLogRepository auditLogRepository,
                        UserRepository userRepository) {
        this.auditLogRepository = auditLogRepository;
        this.userRepository = userRepository;
    }

    /**
     * Records a successful authentication. Actor = the user who proved
     * their identity.
     */
    public void recordLoginSuccess(User user, String ipAddress, String userAgent) {
        try {
            AuditLog row = new AuditLog();
            row.setAction(AuditAction.USER_LOGIN);
            row.setActor(user);
            row.setIpAddress(clamp(ipAddress, IP_MAX));
            row.setDescription(clamp(
                    "Successful login for " + user.getEmail()
                            + ". User-Agent: " + textOrNone(userAgent),
                    DESCRIPTION_MAX));
            auditLogRepository.save(row);
        } catch (Exception e) {
            log.error("AUDIT WRITE FAILED - USER_LOGIN user={} ip={}",
                    user == null ? "(null)" : user.getEmail(), ipAddress, e);
        }
    }

    /**
     * Records a failed authentication attempt.
     *
     * <p>Actor is deliberately NULL: nobody proved who they were, and an
     * attack aimed at an account is not a record of that account's
     * actions. The attempted email always goes into the description, so
     * the question "did anyone try to log in as X?" stays answerable
     * even after account X is deleted. When the email matches a live
     * account, targetReference additionally points at it in the
     * structured "user:id" form.
     *
     * <p>The description records the raw submitted email (trimmed); the
     * account lookup uses the lowercased form. The attempted password
     * is never passed in and never recorded.
     */
    public void recordLoginFailure(String attemptedEmail, String failureReason,
                                   String ipAddress, String userAgent) {
        try {
            String raw = attemptedEmail == null ? "" : attemptedEmail.trim();

            AuditLog row = new AuditLog();
            row.setAction(AuditAction.LOGIN_FAILED);
            row.setIpAddress(clamp(ipAddress, IP_MAX));
            row.setDescription(clamp(
                    "Failed login (" + textOrNone(failureReason) + ") for email: "
                            + textOrNone(raw)
                            + ". User-Agent: " + textOrNone(userAgent),
                    DESCRIPTION_MAX));

            if (!raw.isEmpty()) {
                Optional<User> target = userRepository.findByEmail(raw.toLowerCase());
                target.ifPresent(u -> row.setTargetReference(
                        clamp("user:" + u.getId(), TARGET_REFERENCE_MAX)));
            }

            auditLogRepository.save(row);
        } catch (Exception e) {
            log.error("AUDIT WRITE FAILED - LOGIN_FAILED email={} ip={}",
                    attemptedEmail, ipAddress, e);
        }
    }

    /**
     * Records an authenticated user failing a secondary secret check -
     * the current-password gate on account changes, a delivery
     * confirmation code, or a return collection code.
     *
     * <p>Unlike LOGIN_FAILED, these attempts have a proven performer:
     * the caller is logged in, so actor = that user. targetReference
     * carries the affected entity ("transaction:42", "return:7") on the
     * code paths; the account operations leave it null because the
     * target is the actor's own account. The submitted secret is never
     * passed in and never recorded.
     */
    public void recordVerificationFailure(User actor, String operation,
                                          String targetReference, String clientIp) {
        try {
            AuditLog row = new AuditLog();
            row.setAction(AuditAction.VERIFICATION_FAILED);
            row.setActor(actor);
            row.setIpAddress(clamp(clientIp, IP_MAX));
            row.setTargetReference(clamp(targetReference, TARGET_REFERENCE_MAX));
            row.setDescription(clamp(
                    "Verification failed for "
                            + (actor == null ? "(unknown)" : actor.getEmail())
                            + ": " + textOrNone(operation),
                    DESCRIPTION_MAX));
            auditLogRepository.save(row);
        } catch (Exception e) {
            log.error("AUDIT WRITE FAILED - VERIFICATION_FAILED actor={} operation={} ip={}",
                    actor == null ? "(null)" : actor.getEmail(), operation, clientIp, e);
        }
    }

    /**
     * Records the startup seeder creating an administrator account.
     *
     * <p>Actor is NULL per the system-actor rule: the system created the
     * account automatically; the new admin did not perform the action.
     * The seeded account is the TARGET of the event, referenced in the
     * structured "user:id" form.
     */
    public void recordAdminSeeded(User admin) {
        try {
            AuditLog row = new AuditLog();
            row.setAction(AuditAction.SECURITY_EVENT);
            row.setTargetReference(clamp("user:" + admin.getId(), TARGET_REFERENCE_MAX));
            row.setDescription(clamp(
                    "Admin account seeded on startup: " + admin.getEmail(),
                    DESCRIPTION_MAX));
            auditLogRepository.save(row);
        } catch (Exception e) {
            log.error("AUDIT WRITE FAILED - SECURITY_EVENT admin seed email={}",
                    admin == null ? "(null)" : admin.getEmail(), e);
        }
    }

    /**
     * Records a security-significant event performed by a KNOWN actor — e.g.
     * an admin resetting a locked delivery/return code. Unlike recordAdminSeeded
     * (system-actor, null admin per the system-actor rule), this carries the
     * acting user. Best-effort: an audit-write failure is logged, never
     * propagated, so telemetry can't break the operation it records.
     */
    public void recordSecurityEvent(User actor, String targetReference, String description) {
        try {
            AuditLog row = new AuditLog();
            row.setAction(AuditAction.SECURITY_EVENT);
            row.setActor(actor);
            row.setTargetReference(clamp(targetReference, TARGET_REFERENCE_MAX));
            row.setDescription(clamp(description, DESCRIPTION_MAX));
            auditLogRepository.save(row);
        } catch (Exception e) {
            log.error("AUDIT WRITE FAILED - SECURITY_EVENT actor={} target={}",
                    actor == null ? "(null)" : actor.getEmail(), targetReference, e);
        }
    }

    private static String clamp(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String textOrNone(String value) {
        return (value == null || value.isBlank()) ? "(none)" : value;
    }
}