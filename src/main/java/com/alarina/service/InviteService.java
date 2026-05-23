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
import com.alarina.controller.dto.SendInviteRequest;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.TransactionInvite;
import com.alarina.model.enums.InviteStatus;
import com.alarina.repository.TransactionInviteRepository;
import java.util.List;
import org.springframework.security.access.AccessDeniedException;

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
    private final TransactionInviteRepository transactionInviteRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final String hmacSecret;

    public InviteService(InviteLinkRepository inviteLinkRepository,
                         TransactionInviteRepository transactionInviteRepository,
                         UserRepository userRepository,
                         NotificationService notificationService,
                         @Value("${alarina.security.hmac-secret}") String hmacSecret) {
        this.inviteLinkRepository = inviteLinkRepository;
        this.transactionInviteRepository = transactionInviteRepository;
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


    // ══════════════════════════════════════════════════════════════════
    // Part B — In-platform transaction invites
    // ══════════════════════════════════════════════════════════════════

    /**
     * Send an in-platform invite to an existing user, identified by
     * email OR phone number. The recipient receives a notification and
     * sees the invite in their inbox until they accept or reject.
     *
     * <p>Throws if recipient not found, if sender tries to invite
     * themselves, or if validation fails.
     */
    @Transactional(rollbackFor = Exception.class)
    public TransactionInvite sendInPlatformInvite(User sender, SendInviteRequest request) {
        User managedSender = userRepository.findById(sender.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "Sender not found: " + sender.getId()));

        User recipient = findUserByIdentifier(request.recipientIdentifier());
        if (recipient.getId().equals(managedSender.getId())) {
            throw new EntityValidationException("Cannot send an invite to yourself");
        }

        TransactionInvite invite = new TransactionInvite();
        invite.setSender(managedSender);
        invite.setRecipient(recipient);
        invite.setRecipientIdentifier(request.recipientIdentifier().trim());
        invite.setItemTitle(blankToNull(request.itemTitle()));
        invite.setProposedAmount(request.proposedAmount());
        invite.setIntent(request.intent());
        invite.setMessage(blankToNull(request.message()));
        invite.setStatus(InviteStatus.PENDING);
        invite.setExpiresAt(Instant.now().plus(72, ChronoUnit.HOURS));

        TransactionInvite saved = transactionInviteRepository.save(invite);

        // Build a helpful notification body for the recipient
        StringBuilder body = new StringBuilder();
        body.append(managedSender.getFullName())
                .append(" sent you a transaction invite.");
        if (invite.getItemTitle() != null) {
            body.append(" Item: \"").append(invite.getItemTitle()).append("\".");
        }
        if (invite.getProposedAmount() != null) {
            body.append(" Proposed amount: NGN ").append(invite.getProposedAmount()).append(".");
        }
        if (invite.getIntent() != null) {
            body.append(" Intent: ").append(invite.getIntent().name()).append(".");
        }
        if (invite.getMessage() != null) {
            body.append(" Message: ").append(invite.getMessage());
        }
        notificationService.createInAppNotification(
                recipient, "New Transaction Invite", body.toString());

        log.info("Transaction invite sent: id={}, senderId={}, recipientId={}, intent={}",
                saved.getId(), managedSender.getId(), recipient.getId(), saved.getIntent());
        return saved;
    }

    /**
     * Returns the recipient's PENDING invites, newest first.
     */
    @Transactional(readOnly = true)
    public List<TransactionInvite> listInbox(User recipient) {
        User managed = userRepository.findById(recipient.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "Recipient not found: " + recipient.getId()));
        return transactionInviteRepository
                .findByRecipientAndStatusOrderByCreatedAtDesc(managed, InviteStatus.PENDING);
    }

    /**
     * Recipient accepts a pending invite. Sender is notified.
     * If the invite has expired, status is flipped to EXPIRED and an
     * InvalidStateException is thrown.
     */
    @Transactional(rollbackFor = Exception.class)
    public TransactionInvite acceptInvite(Long inviteId, User accepter) {
        TransactionInvite invite = transactionInviteRepository.findById(inviteId)
                .orElseThrow(() -> new EntityValidationException(
                        "Invite not found: " + inviteId));

        if (!invite.getRecipient().getId().equals(accepter.getId())) {
            throw new AccessDeniedException("Only the recipient can accept this invite");
        }
        if (invite.getStatus() != InviteStatus.PENDING) {
            throw new InvalidStateException(
                    "Invite can only be accepted from PENDING state. Current: " + invite.getStatus());
        }
        if (invite.isExpired()) {
            invite.setStatus(InviteStatus.EXPIRED);
            transactionInviteRepository.save(invite);
            throw new InvalidStateException("This invite has expired");
        }

        Instant now = Instant.now();
        invite.setStatus(InviteStatus.ACCEPTED);
        invite.setAcceptedAt(now);
        TransactionInvite saved = transactionInviteRepository.save(invite);

        notificationService.createInAppNotification(
                invite.getSender(),
                "Invite Accepted",
                invite.getRecipient().getFullName() + " accepted your transaction invite"
                        + (invite.getItemTitle() != null ? " for \"" + invite.getItemTitle() + "\"" : "")
                        + ". You can now create the transaction in your dashboard.");

        log.info("Transaction invite accepted: id={}, recipientId={}, senderId={}",
                saved.getId(), invite.getRecipient().getId(), invite.getSender().getId());
        return saved;
    }

    /**
     * Recipient rejects a pending invite with an optional reason.
     */
    @Transactional(rollbackFor = Exception.class)
    public TransactionInvite rejectInvite(Long inviteId, User rejecter, String reason) {
        TransactionInvite invite = transactionInviteRepository.findById(inviteId)
                .orElseThrow(() -> new EntityValidationException(
                        "Invite not found: " + inviteId));

        if (!invite.getRecipient().getId().equals(rejecter.getId())) {
            throw new AccessDeniedException("Only the recipient can reject this invite");
        }
        if (invite.getStatus() != InviteStatus.PENDING) {
            throw new InvalidStateException(
                    "Invite can only be rejected from PENDING state. Current: " + invite.getStatus());
        }

        Instant now = Instant.now();
        invite.setStatus(InviteStatus.REJECTED);
        invite.setRejectedAt(now);
        invite.setRejectionReason(blankToNull(reason));
        TransactionInvite saved = transactionInviteRepository.save(invite);

        StringBuilder body = new StringBuilder();
        body.append(invite.getRecipient().getFullName())
                .append(" declined your transaction invite");
        if (invite.getItemTitle() != null) {
            body.append(" for \"").append(invite.getItemTitle()).append("\"");
        }
        body.append(".");
        if (invite.getRejectionReason() != null) {
            body.append(" Reason: ").append(invite.getRejectionReason());
        }
        notificationService.createInAppNotification(
                invite.getSender(), "Invite Declined", body.toString());

        log.info("Transaction invite rejected: id={}, recipientId={}, senderId={}",
                saved.getId(), invite.getRecipient().getId(), invite.getSender().getId());
        return saved;
    }

    /**
     * Look up a registered user by email first, then by phone number.
     * Throws if no user matches.
     */
    private User findUserByIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            throw new EntityValidationException("Recipient identifier is required");
        }
        String trimmed = identifier.trim();
        Optional<User> byEmail = userRepository.findByEmail(trimmed);
        if (byEmail.isPresent()) return byEmail.get();
        Optional<User> byPhone = userRepository.findByPhoneNumber(trimmed);
        if (byPhone.isPresent()) return byPhone.get();
        throw new EntityValidationException(
                "No registered user found with identifier: " + trimmed);
    }

    private String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}