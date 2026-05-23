package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.InviteLink;
import com.alarina.model.entity.User;
import com.alarina.repository.InviteLinkRepository;
import com.alarina.repository.UserRepository;
import com.alarina.util.HmacUtil;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages the invitation lifecycle.
 *
 * <p>Part A — external invite links (single-use): a registered user
 * generates a shareable link with a strong token and an optional note.
 * A non-user registers via the link; the link is marked used and the
 * inviter is notified.
 *
 * <p>Part B (next chunk) will add in-platform transaction invites
 * between existing users.
 */
@Service
public class InviteService {

    private static final Logger log = LoggerFactory.getLogger(InviteService.class);

    /** How long a link stays valid after creation. */
    private static final int EXPIRY_HOURS = 72;

    /** Length of the human-shareable portion of the token, in hex chars. */
    private static final int TOKEN_LENGTH = 32;

    private final InviteLinkRepository inviteLinkRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final String hmacSecret;

    public InviteService(InviteLinkRepository inviteLinkRepository,
                         UserRepository userRepository,
                         NotificationService notificationService,
                         @Value("${alarina.security.hmac-secret}") String hmacSecret) {
        this.inviteLinkRepository = inviteLinkRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
        this.hmacSecret = hmacSecret;
    }

    // ── External invite link generation ────────────────────────────────

    /**
     * Generate a fresh single-use invite link for the given user.
     *
     * <p>Token: 32 hex chars derived from HMAC-SHA512 of
     * inviter_id + epoch_ms + UUID. 128 bits of entropy — collision-
     * resistant. A defensive 5-attempt loop guards against the
     * astronomically unlikely collision.
     *
     * @param inviter the authenticated user
     * @param note    optional context shown to the inviter and stored
     *                with the link. Null/blank is fine.
     */
    @Transactional(rollbackFor = Exception.class)
    public InviteLink generateInviteLink(User inviter, String note) {
        User managedInviter = userRepository.findById(inviter.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "Inviter not found: " + inviter.getId()));

        String token = generateUniqueToken(managedInviter.getId());

        InviteLink link = new InviteLink();
        link.setInviter(managedInviter);
        link.setToken(token);
        link.setNote(note != null && !note.isBlank() ? note.trim() : null);
        link.setUsed(false);
        link.setExpiresAt(Instant.now().plus(EXPIRY_HOURS, ChronoUnit.HOURS));

        InviteLink saved = inviteLinkRepository.save(link);
        log.info("Invite link generated: id={}, inviterId={}, expiresAt={}",
                saved.getId(), managedInviter.getId(), saved.getExpiresAt());
        return saved;
    }

    private String generateUniqueToken(Long inviterId) {
        for (int attempt = 0; attempt < 5; attempt++) {
            String seed = inviterId + ":" + Instant.now().toEpochMilli()
                    + ":" + UUID.randomUUID();
            String token = HmacUtil.computeHmac(seed, hmacSecret).substring(0, TOKEN_LENGTH);
            if (inviteLinkRepository.findByToken(token).isEmpty()) {
                return token;
            }
            log.warn("Token collision on attempt {} — retrying", attempt);
        }
        throw new IllegalStateException(
                "Failed to generate a unique invite token after 5 attempts");
    }

    // ── Signup-time consumption ────────────────────────────────────────

    /**
     * Called from AuthController.register when the registration came
     * via an invite link. Marks the link used, sets usedAt, and
     * notifies the inviter.
     *
     * <p>Designed to NEVER throw — invite processing must not break
     * registration. Invalid/expired/already-used tokens are logged
     * and silently ignored.
     */
    @Transactional(rollbackFor = Exception.class)
    public void processExternalInviteOnSignup(String token, User newUser) {
        if (token == null || token.isBlank()) {
            return;
        }
        Optional<InviteLink> opt = inviteLinkRepository.findByToken(token);
        if (opt.isEmpty()) {
            log.info("Invite token not recognized — newUserId={}, token={}",
                    newUser.getId(), maskToken(token));
            return;
        }
        InviteLink link = opt.get();

        if (link.isUsed()) {
            log.info("Invite link already used — linkId={}, originallyUsedAt={}, newUserId={}",
                    link.getId(), link.getUsedAt(), newUser.getId());
            return;
        }
        if (Instant.now().isAfter(link.getExpiresAt())) {
            log.info("Invite link expired — linkId={}, expiresAt={}, newUserId={}",
                    link.getId(), link.getExpiresAt(), newUser.getId());
            return;
        }

        Instant now = Instant.now();
        link.setUsed(true);
        link.setUsedAt(now);
        inviteLinkRepository.save(link);

        StringBuilder body = new StringBuilder();
        body.append(newUser.getFullName())
                .append(" (").append(newUser.getEmail())
                .append(") just joined Alarina via your invite link!");
        if (link.getNote() != null && !link.getNote().isBlank()) {
            body.append(" Note: ").append(link.getNote());
        }
        notificationService.createInAppNotification(
                link.getInviter(), "Invite Accepted", body.toString());

        log.info("Invite link consumed: linkId={}, inviterId={}, newUserId={}, usedAt={}",
                link.getId(), link.getInviter().getId(), newUser.getId(), now);
    }

    /** Mask a token for safe logging — first 6 chars only. */
    private String maskToken(String token) {
        if (token == null || token.length() <= 6) return "***";
        return token.substring(0, 6) + "***";
    }
}