package com.alarina.service;

import com.alarina.controller.dto.CreateTransactionRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.ReferralLink;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.InviteIntent;
import com.alarina.model.enums.PickupType;
import com.alarina.model.enums.UserRole;
import com.alarina.model.enums.*;
import com.alarina.repository.ReferralLinkRepository;
import com.alarina.repository.UserRepository;
import com.alarina.util.PhoneNumberCanonicalizer;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.alarina.controller.dto.SendInviteRequest;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.TransactionInvite;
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
 * <p>Part B — in-platform transaction invites: a buyer sends an invite
 * carrying the full deal to a recipient (registered or not). On acceptance
 * the real transaction is created and both parties are bound. Recipients
 * without an account yet are linked when they sign up via the invite token.
 */
@Service
public class InviteService {

    private static final Logger log = LoggerFactory.getLogger(InviteService.class);

    /** How long a referral link stays valid after creation. A referral is a
     *  single-use "come join Alarina" link, not time-sensitive like a specific
     *  deal - so it lives far longer than a transaction invite. */
    private static final int REFERRAL_LINK_EXPIRY_HOURS = 720; // 30 days
    /** How long a transaction invite stays valid after creation. Shorter than a
     *  referral link — a deal offer shouldn't sit open indefinitely. */
    private static final int TRANSACTION_INVITE_EXPIRY_HOURS = 24;

    /** Random bytes per token. 16 bytes formats to 32 hex chars. */
    private static final int TOKEN_BYTES = 16;

    private static final SecureRandom TOKEN_RNG = new SecureRandom();

    private final ReferralLinkRepository referralLinkRepository;
    private final TransactionInviteRepository transactionInviteRepository;
    private final UserRepository userRepository;
    private final NotificationService notificationService;
    private final TransactionService transactionService;

    /** Browser-facing base URL (ngrok in dev, real domain in prod) — used to
     *  build shareable invite links, the same mechanism the payment callbacks use. */
    @org.springframework.beans.factory.annotation.Value("${alarina.public-base-url}")
    private String publicBaseUrl;

    public InviteService(ReferralLinkRepository referralLinkRepository,
                         TransactionInviteRepository transactionInviteRepository,
                         UserRepository userRepository,
                         NotificationService notificationService,
                         TransactionService transactionService) {
        this.referralLinkRepository = referralLinkRepository;
        this.transactionInviteRepository = transactionInviteRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
        this.transactionService = transactionService;
    }

    // ── External invite link generation ────────────────────────────────

    /**
     * Generate a fresh single-use referral link for the given user.
     *
     * <p>Token: 32 hex chars from 16 SecureRandom bytes - a full
     * 128 bits of entropy. A defensive 5-attempt loop guards against
     * the astronomically unlikely collision.
     *
     * @param inviter the authenticated user
     * @param note    optional context shown to the inviter and stored
     *                with the link. Null/blank is fine.
     */
    @Transactional(rollbackFor = Exception.class)
    public ReferralLink generateReferralLink(User inviter, String note) {
        User managedInviter = userRepository.findById(inviter.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "Inviter not found: " + inviter.getId()));

        String token = generateUniqueReferralToken();

        ReferralLink link = new ReferralLink();
        link.setInviter(managedInviter);
        link.setToken(token);
        link.setNote(note != null && !note.isBlank() ? note.trim() : null);
        link.setUsed(false);
        link.setExpiresAt(Instant.now().plus(REFERRAL_LINK_EXPIRY_HOURS, ChronoUnit.HOURS));

        ReferralLink saved = referralLinkRepository.save(link);
        log.info("Referral link generated: id={}, inviterId={}, expiresAt={}",
                saved.getId(), managedInviter.getId(), saved.getExpiresAt());
        return saved;
    }

    /**
     * The full shareable URL for a referral token — the sign-up page carrying
     * the token, which credits the referrer when a new person registers through
     * it. Built from the same public base URL the transaction-invite links use.
     */
    public String referralUrl(String token) {
        return publicBaseUrl + "/auth/register?token=" + token;
    }

    /**
     * All referral links a user has generated, newest first — for their
     * "Refer a friend" page. Read-only; wraps the repository ordering query.
     */
    @Transactional(readOnly = true)
    public List<ReferralLink> listReferralsBy(User inviter) {
        return referralLinkRepository.findVisibleByInviter(inviter);
    }

    /**
     * Hide a settled referral from the inviter's list (soft delete — the row is
     * kept). Two guards: the caller must OWN it, and it must be SETTLED (Joined
     * or expired). A live PENDING referral is refused — hiding a still-usable
     * link would misrepresent it as gone. Never hard-deletes.
     */
    @Transactional(rollbackFor = Exception.class)
    public void hideReferral(Long referralId, User user) {
        ReferralLink link = referralLinkRepository.findById(referralId)
                .orElseThrow(() -> new EntityValidationException("Referral not found."));
        if (!link.getInviter().getId().equals(user.getId())) {
            throw new AccessDeniedException("That referral link isn't yours.");
        }
        boolean settled = link.isUsed() || link.isExpired();
        if (!settled) {
            throw new InvalidStateException(
                    "A referral link can't be hidden while it's still active. It can be "
                            + "hidden once it's been used or has expired.");
        }
        link.setHidden(true);
        referralLinkRepository.save(link);
    }

    private String generateUniqueReferralToken() {
        for (int attempt = 0; attempt < 5; attempt++) {
            byte[] raw = new byte[TOKEN_BYTES];
            TOKEN_RNG.nextBytes(raw);
            String token = HexFormat.of().formatHex(raw);
            if (referralLinkRepository.findByToken(token).isEmpty()) {
                return token;
            }
            log.warn("Referral token collision on attempt {} - retrying", attempt);
        }
        throw new IllegalStateException(
                "Failed to generate a unique referral token after 5 attempts");
    }

    /**
     * Generate a unique token for a transaction invite. Parallel to the
     * referral-link generator above but checks the transaction-invite table —
     * the two are separate token namespaces.
     */
    private String generateUniqueTransactionInviteToken() {
        for (int attempt = 0; attempt < 5; attempt++) {
            byte[] raw = new byte[TOKEN_BYTES];
            TOKEN_RNG.nextBytes(raw);
            String token = HexFormat.of().formatHex(raw);
            if (!transactionInviteRepository.existsByToken(token)) {
                return token;
            }
            log.warn("Transaction-invite token collision on attempt {} - retrying", attempt);
        }
        throw new IllegalStateException(
                "Failed to generate a unique transaction-invite token after 5 attempts");
    }

    // ── Signup-time consumption ────────────────────────────────────────

    /**
     * Called from AuthController.register when the registration came
     * via a referral link. Marks the link used, sets usedAt, and
     * notifies the referrer.
     *
     * <p>Designed to NEVER throw — referral processing must not break
     * registration. Invalid/expired/already-used tokens are logged
     * and silently ignored.
     */
    @Transactional(rollbackFor = Exception.class)
    public void processReferralOnSignup(String token, User newUser) {
        if (token == null || token.isBlank()) {
            return;
        }
        Optional<ReferralLink> opt = referralLinkRepository.findByToken(token);
        if (opt.isEmpty()) {
            log.info("Referral token not recognized — newUserId={}, token={}",
                    newUser.getId(), maskToken(token));
            return;
        }
        ReferralLink link = opt.get();

        if (link.isUsed()) {
            log.info("Referral link already used — linkId={}, originallyUsedAt={}, newUserId={}",
                    link.getId(), link.getUsedAt(), newUser.getId());
            return;
        }
        if (Instant.now().isAfter(link.getExpiresAt())) {
            log.info("Referral link expired — linkId={}, expiresAt={}, newUserId={}",
                    link.getId(), link.getExpiresAt(), newUser.getId());
            return;
        }

        Instant now = Instant.now();
        link.setUsed(true);
        link.setUsedAt(now);
        referralLinkRepository.save(link);

        StringBuilder body = new StringBuilder();
        // Only the new user's NAME — deliberately NOT their email. The referrer
        // has a legitimate interest in knowing who joined via their link, but the
        // new user didn't consent to sharing their contact details with whoever's
        // link they clicked; the name serves the notice without leaking the email.
        body.append(newUser.getFullName())
                .append(" just joined Alarina via your referral link!");
        if (link.getNote() != null && !link.getNote().isBlank()) {
            body.append(" Note: ").append(link.getNote());
        }
        notificationService.createInAppNotification(
                link.getInviter(), "Someone joined via your referral", body.toString());

        log.info("Referral link consumed: linkId={}, inviterId={}, newUserId={}, usedAt={}",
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

        // Only buyers create transaction invites. Sellers can't initiate a
        // transaction, so they generate referral links instead.
        if (managedSender.getRole() != UserRole.BUYER) {
            throw new EntityValidationException(
                    "Only buyers can send a transaction invite.");
        }

        // The recipient may or may not already have an account. If they do, we
        // link them now; if not, the invite stands with a null recipient and
        // travels by token — the account is bound when they sign up via the link.
        User recipient = findUserByIdentifierOrNull(request.recipientIdentifier());
        if (recipient != null && recipient.getId().equals(managedSender.getId())) {
            throw new EntityValidationException("Cannot send an invite to yourself");
        }
        // Send-time role gate: a registered recipient must be a SELLER, because
        // accepting the invite makes them the seller. (An unregistered recipient
        // is registered as a seller when they sign up via the link.)
        if (recipient != null && recipient.getRole() != UserRole.SELLER) {
            throw new EntityValidationException(
                    "This person is registered as a buyer and can't sell on Alarina. You can "
                            + "only send a transaction invite to a seller.");
        }

        // MODE-CONDITIONAL validation — copied from
        // TransactionService.createTransaction so a send that passes here will
        // also pass transaction creation at acceptance (send-time == create-time).
        String deliveryAddress = blankToNull(request.deliveryAddress());
        if (request.deliveryMode() != DeliveryMode.PICKUP && deliveryAddress == null) {
            throw EntityValidationException.forField("deliveryAddress",
                    "A delivery address is required for courier and local-dispatch deliveries.");
        }
        String pickupLocation = blankToNull(request.pickupLocation());
        PickupType pickupType = request.pickupType();
        if (request.deliveryMode() == DeliveryMode.PICKUP) {
            if (pickupType == null) {
                throw EntityValidationException.forField("pickupType",
                        "Select how the item will be collected — at the seller's store, or at "
                                + "an agreed meeting place.");
            }
            if (pickupLocation == null) {
                throw EntityValidationException.forField("pickupLocation",
                        "A pickup location is required — the store address, or the meeting "
                                + "place you've agreed.");
            }
        } else {
            // Non-PICKUP: silently drop any stray pickup fields (same tolerance
            // as createTransaction — the form disables them for other modes).
            pickupType = null;
            pickupLocation = null;
        }

        TransactionInvite invite = new TransactionInvite();
        invite.setSender(managedSender);
        invite.setRecipient(recipient);
        invite.setRecipientIdentifier(request.recipientIdentifier().trim());
        invite.setToken(generateUniqueTransactionInviteToken());
        invite.setItemTitle(blankToNull(request.itemTitle()));
        invite.setItemDescription(blankToNull(request.itemDescription()));
        // proposedAmount holds the agreed price — "proposed" until the recipient
        // accepts, "agreed" after; mapped to the transaction's agreedAmount at
        // acceptance. (The DTO calls it agreedAmount; the invite entity keeps
        // proposedAmount to reflect its pre-acceptance status.)
        invite.setProposedAmount(request.agreedAmount());
        invite.setDeliveryMode(request.deliveryMode());
        invite.setDeliveryDeadline(request.deliveryDeadline());
        invite.setDeliveryAddress(deliveryAddress);
        invite.setPickupType(pickupType);
        invite.setPickupLocation(pickupLocation);
        // Intent is fixed: a buyer-created invite is always an offer to buy.
        invite.setIntent(InviteIntent.OFFER_TO_BUY);
        invite.setMessage(blankToNull(request.message()));
        invite.setStatus(InviteStatus.PENDING);
        invite.setExpiresAt(Instant.now().plus(TRANSACTION_INVITE_EXPIRY_HOURS, ChronoUnit.HOURS));

        TransactionInvite saved = transactionInviteRepository.save(invite);

        // Notify the recipient IN-APP only when they already have an account.
        // An unregistered recipient has no account to notify — they'll act on
        // the invite link when they sign up.
        if (recipient != null) {
            StringBuilder body = new StringBuilder();
            body.append(managedSender.getFullName())
                    .append(" has sent you a transaction invite.");
            if (invite.getItemTitle() != null) {
                body.append("\n\nItem: ").append(invite.getItemTitle());
            }
            if (invite.getProposedAmount() != null) {
                // Whole naira if the amount has no kobo, else two decimals.
                java.math.BigDecimal amt = invite.getProposedAmount();
                String pattern = amt.stripTrailingZeros().scale() <= 0 ? "#,##0" : "#,##0.00";
                java.text.DecimalFormat fmt = new java.text.DecimalFormat(pattern);
                body.append("\nAmount: \u20A6").append(fmt.format(amt));
            }
            if (invite.getMessage() != null && !invite.getMessage().isBlank()) {
                body.append("\n\nMessage from ").append(managedSender.getFullName())
                        .append(":\n\"").append(invite.getMessage().trim()).append("\"");
            }
            // Deadline shown in WAT. Formatted Java-side (reliable for an Instant).
            if (invite.getExpiresAt() != null) {
                String when = invite.getExpiresAt()
                        .atZone(java.time.ZoneId.of("Africa/Lagos"))
                        .format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy 'at' h:mm a"));
                body.append("\n\nPlease accept or decline before ").append(when)
                        .append(". If you don't accept before then, this invitation will "
                                + "expire and no transaction will be created.");
            }
            // Deliberately no invite link in the notification - the recipient opens
            // it from their Invitations inbox; a raw URL here is redundant clutter.
            notificationService.createInAppNotification(
                    recipient, "New Transaction Invite", body.toString());
        }

        log.info("Transaction invite sent: id={}, senderId={}, recipient={}, mode={}",
                saved.getId(), managedSender.getId(),
                recipient != null ? "userId=" + recipient.getId()
                        : "unregistered(" + saved.getRecipientIdentifier() + ")",
                saved.getDeliveryMode());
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
     * The bound recipient accepts a pending invite, which MATERIALISES the real
     * transaction. In one transaction: re-check the gates (bound recipient, not
     * expired, still PENDING, and the accepter must be a SELLER — an invite is an
     * offer to buy, so the accepter becomes the seller), build a
     * CreateTransactionRequest from the invite's stored deal, create the
     * transaction through the normal path (buyer = the invite's sender, seller =
     * the accepter), record seller consent for Local Dispatch so the accept
     * won't be blocked, accept the transaction (INITIATED → ACCEPTED), and mark
     * the invite ACCEPTED. Returns the created transaction so the caller can send
     * the new seller to its detail page.
     */
    @Transactional(rollbackFor = Exception.class)
    public Transaction acceptInvite(String token, User accepter, boolean sellerConsentGiven) {
        TransactionInvite invite = transactionInviteRepository.findByToken(token)
                .orElseThrow(() -> new EntityValidationException(
                        "Invite not found for token"));

        // Gate: only the bound recipient may accept.
        if (invite.getRecipient() == null
                || !invite.getRecipient().getId().equals(accepter.getId())) {
            throw new AccessDeniedException("This invite isn't addressed to you.");
        }
        // Gate: must still be pending.
        if (invite.getStatus() != InviteStatus.PENDING) {
            throw new InvalidStateException(
                    "This invite can no longer be accepted (it's " + invite.getStatus() + ").");
        }
        // Gate: read-time expiry — flip and refuse if it has aged out.
        if (invite.isExpired()) {
            invite.setStatus(InviteStatus.EXPIRED);
            transactionInviteRepository.save(invite);
            throw new InvalidStateException("This invite has expired.");
        }
        // Gate: the accepter must be a SELLER — accepting makes them the seller
        // of the created transaction. (A registered buyer can't sell here.)
        if (accepter.getRole() != UserRole.SELLER) {
            throw new InvalidStateException(
                    "Only a seller can accept a transaction invite. This invite asks you to "
                            + "sell an item, which requires a seller account.");
        }

        // Build the create request from the invite's stored deal. The invite's
        // proposedAmount becomes the transaction's agreedAmount here — "proposed"
        // while the invite was open, "agreed" now that the recipient has accepted
        // and the deal is real. sellerId is the accepter (they become the seller).
        CreateTransactionRequest createRequest = new CreateTransactionRequest(
                accepter.getId(),
                invite.getItemTitle(),
                invite.getItemDescription(),
                invite.getProposedAmount(),
                invite.getDeliveryMode(),
                invite.getDeliveryDeadline(),
                invite.getDeliveryAddress(),
                invite.getPickupType(),
                invite.getPickupLocation());

        // Create the real transaction through the normal path: buyer = the
        // invite's sender, seller = the accepter. Lands in INITIATED.
        Transaction tx = transactionService.createTransaction(invite.getSender(), createRequest);

        // Local Dispatch: acceptTransaction refuses unless the seller has
        // consented. The accepter agreed to the whole deal (delivery mode
        // included) by accepting the invite, so record their consent now —
        // through the guarded service method, on the INITIATED tx, before we
        // accept. (The buyer consents later, post-acceptance, as normal.)
        if (invite.getDeliveryMode() == DeliveryMode.LOCAL_DISPATCH) {
            // The UI is never the guard: the seller must actively consent to
            // Local Dispatch, checked here, not just by the form's checkbox.
            if (!sellerConsentGiven) {
                throw new InvalidStateException(
                        "You must consent to Local Dispatch to accept this invite.");
            }
            transactionService.recordSellerDispatchConsent(tx.getId(), accepter);
        }

        // Accept the transaction (INITIATED → ACCEPTED), reusing the normal
        // acceptance path — the same transition a seller uses in their console.
        transactionService.acceptTransaction(tx.getId(), accepter);

        // Mark the invite consumed.
        invite.setStatus(InviteStatus.ACCEPTED);
        invite.setAcceptedAt(Instant.now());
        transactionInviteRepository.save(invite);

        log.info("Transaction invite accepted and materialised: inviteId={}, txId={}, "
                        + "senderId={}, accepterId={}",
                invite.getId(), tx.getId(), invite.getSender().getId(), accepter.getId());
        return tx;
    }

    /**
     * The bound recipient declines a pending invite with an optional reason. The
     * sender is notified. No transaction is created.
     */
    @Transactional(rollbackFor = Exception.class)
    public TransactionInvite declineInvite(String token, User recipient, String reason) {
        TransactionInvite invite = transactionInviteRepository.findByToken(token)
                .orElseThrow(() -> new EntityValidationException(
                        "Invite not found for token"));

        if (invite.getRecipient() == null
                || !invite.getRecipient().getId().equals(recipient.getId())) {
            throw new AccessDeniedException("This invite isn't addressed to you.");
        }
        if (invite.getStatus() != InviteStatus.PENDING) {
            throw new InvalidStateException(
                    "This invite can no longer be declined (it's " + invite.getStatus() + ").");
        }

        invite.setStatus(InviteStatus.REJECTED);
        invite.setRejectedAt(Instant.now());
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

        log.info("Transaction invite declined: inviteId={}, recipientId={}, senderId={}",
                saved.getId(), invite.getRecipient().getId(), invite.getSender().getId());
        return saved;
    }

    /**
     * Read-only helper for the landing page — resolve an invite by token with
     * both parties fetched. Returns empty when the token matches nothing.
     */
    @Transactional(readOnly = true)
    public Optional<TransactionInvite> findByTokenForLanding(String token) {
        return transactionInviteRepository.findByToken(token);
    }

    /**
     * Read-time expiry for the landing page — if a still-PENDING invite has aged
     * past its deadline, flip it to EXPIRED. A no-op for any other state or a
     * still-live invite. Its own transaction so the flip persists on a GET.
     */
    @Transactional(rollbackFor = Exception.class)
    public void markExpiredIfNeeded(TransactionInvite invite) {
        if (invite.getStatus() == InviteStatus.PENDING && invite.isExpired()) {
            invite.setStatus(InviteStatus.EXPIRED);
            transactionInviteRepository.save(invite);
        }
    }

    /**
     * True if this token resolves to a live (PENDING, not expired) transaction
     * invite — used at registration to decide whether to force the seller role.
     * A missing, used, or expired token returns false, so a garbage ?invite=
     * value never overrides the role the person picked on the form. Read-only,
     * never throws.
     */
    @Transactional(readOnly = true)
    public boolean isBindableInvite(String token) {
        if (token == null || token.isBlank()) {
            return false;
        }
        return transactionInviteRepository.findByToken(token)
                .filter(inv -> inv.getStatus() == InviteStatus.PENDING)
                .filter(inv -> !inv.isExpired())
                .isPresent();
    }

    /**
     * Bind a newly-registered account to a transaction invite, called from
     * registration when the person arrived via an invite link. Mirrors
     * processReferralOnSignup's contract: it must NEVER throw — a failure
     * here must not break registration — so every problem is logged and ignored.
     *
     * <p>The account is bound only if it's the intended recipient: the new
     * account's email or phone must match the invite's recipientIdentifier (the
     * same normalised check the landing page uses). This stops someone signing
     * up with a different email from capturing an invite that wasn't for them.
     */
    @Transactional(rollbackFor = Exception.class)
    public void bindTransactionInviteOnSignup(String token, User newUser) {
        if (token == null || token.isBlank()) {
            return;
        }
        Optional<TransactionInvite> opt = transactionInviteRepository.findByToken(token);
        if (opt.isEmpty()) {
            log.info("Transaction-invite token not recognized on signup — newUserId={}, token={}",
                    newUser.getId(), maskToken(token));
            return;
        }
        TransactionInvite invite = opt.get();

        if (invite.getStatus() != InviteStatus.PENDING) {
            log.info("Transaction invite not pending on signup — inviteId={}, status={}, newUserId={}",
                    invite.getId(), invite.getStatus(), newUser.getId());
            return;
        }
        if (invite.isExpired()) {
            log.info("Transaction invite expired on signup — inviteId={}, newUserId={}",
                    invite.getId(), newUser.getId());
            return;
        }
        if (invite.getRecipient() != null) {
            log.info("Transaction invite already bound on signup — inviteId={}, newUserId={}",
                    invite.getId(), newUser.getId());
            return;
        }
        if (!identifierMatchesUser(invite.getRecipientIdentifier(), newUser)) {
            log.info("Signup identifier did not match invite recipient — inviteId={}, newUserId={}",
                    invite.getId(), newUser.getId());
            return;
        }

        invite.setRecipient(newUser);
        transactionInviteRepository.save(invite);
        log.info("Transaction invite bound to new account — inviteId={}, newUserId={}",
                invite.getId(), newUser.getId());
    }


    /**
     * Landing-page late-bind: if this unbound invite's recipientIdentifier matches
     * the logged-in viewer (same normalised rule as the signup bind), bind them.
     * Never throws; a no-op if already bound or no match. The passed invite is
     * re-fetched inside the transaction so the save is on a managed entity.
     */
    @Transactional(rollbackFor = Exception.class)
    public void bindInviteToViewerIfMatch(TransactionInvite invite, User viewer) {
        if (invite == null || viewer == null) {
            return;
        }
        Optional<TransactionInvite> opt = transactionInviteRepository.findByToken(invite.getToken());
        if (opt.isEmpty()) {
            return;
        }
        TransactionInvite managed = opt.get();
        if (managed.getRecipient() != null
                || managed.getStatus() != InviteStatus.PENDING
                || managed.isExpired()) {
            return;
        }
        if (!identifierMatchesUser(managed.getRecipientIdentifier(), viewer)) {
            return;
        }
        managed.setRecipient(viewer);
        transactionInviteRepository.save(managed);
        // Reflect the binding on the caller's instance so the fork sees it.
        invite.setRecipient(viewer);
        log.info("Transaction invite late-bound at landing — inviteId={}, viewerId={}",
                managed.getId(), viewer.getId());
    }

    /**
     * Shared, normalised match between an invite's recipientIdentifier (an email
     * or phone) and a user. Both sides trimmed; email compared case-insensitively,
     * phone compared by canonical E.164 form (formats match across 0... / +234...
     * spellings). Used by both the signup bind and the landing late-bind so the
     * rule can't drift between the two.
     */
    private boolean identifierMatchesUser(String recipientIdentifier, User user) {
        if (recipientIdentifier == null) {
            return false;
        }
        String id = recipientIdentifier.trim();
        if (id.isEmpty()) {
            return false;
        }
        String email = user.getEmail() == null ? "" : user.getEmail().trim();
        if (id.equalsIgnoreCase(email)) {
            return true;
        }
        // Phone match by canonical form, so a stored identifier and the user's
        // phone match even if one was written 08012345678 and the other
        // +2348012345678. If the identifier isn't a phone (tryCanonicalize null),
        // there's no phone match. The user's phone is already canonical in
        // storage, but canonicalise it too so the comparison is symmetric and
        // robust to any legacy value.
        String idPhone = PhoneNumberCanonicalizer.tryCanonicalize(id);
        String userPhone = PhoneNumberCanonicalizer.tryCanonicalize(user.getPhoneNumber());
        return idPhone != null && idPhone.equals(userPhone);
    }

    /**
     * Look up a registered user by email first, then by phone number.
     * Returns null when no user matches — the caller keeps the invite alive and
     * lets it travel by token until the recipient signs up. Still throws when the
     * identifier itself is blank (that's a malformed request, not a missing user).
     */
    private User findUserByIdentifierOrNull(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            throw new EntityValidationException("Recipient identifier is required");
        }
        String trimmed = identifier.trim();
        Optional<User> byEmail = userRepository.findByEmail(trimmed);
        if (byEmail.isPresent()) return byEmail.get();
        // Phone lookup uses the canonical E.164 form, so a seller stored as
        // +2348012345678 is found whether the buyer typed that, 08012345678, or
        // with spaces. tryCanonicalize returns null when the identifier isn't a
        // phone at all (e.g. an email that didn't match above) — then there's no
        // phone match to make, and we fall through.
        String canonicalPhone = PhoneNumberCanonicalizer.tryCanonicalize(trimmed);
        if (canonicalPhone != null) {
            Optional<User> byPhone = userRepository.findByPhoneNumber(canonicalPhone);
            if (byPhone.isPresent()) return byPhone.get();
        }
        // No registered user with this identifier — return null, not a throw:
        // the invite still stands and travels by token until they sign up.
        return null;
    }

    private String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    /**
     * Build the shareable absolute URL for a transaction invite from its token,
     * using the browser-facing base URL (the ngrok host in dev, the real domain
     * in production) — the same mechanism the payment callbacks use.
     */
    public String inviteUrl(String token) {
        return publicBaseUrl + "/invite/" + token;
    }

    /**
     * A user's sent transaction invites, newest first — the buyer's sent-invites
     * list.
     */
    @Transactional(readOnly = true)
    public List<TransactionInvite> listSentBy(User sender) {
        return transactionInviteRepository.findVisibleBySender(sender);
    }

    /**
     * Hide a settled sent invite from the sender's list (soft delete — the row
     * is kept; an ACCEPTED invite is a live transaction's origin record). Two
     * guards: the caller must OWN it, and it must be SETTLED. Stale-PENDING seam
     * (third expiry call site): a PENDING invite PAST its expiry is flipped to
     * EXPIRED first (as the landing does), then hidden, in one transaction — so
     * an aged pending invite is treatable as settled. A LIVE pending invite (not
     * yet expired) is refused: it's still acceptable via its link and could still
     * become a transaction. Never hard-deletes.
     */
    @Transactional(rollbackFor = Exception.class)
    public void hideSentInvite(Long inviteId, User user) {
        TransactionInvite invite = transactionInviteRepository.findById(inviteId)
                .orElseThrow(() -> new EntityValidationException("Invite not found."));
        if (!invite.getSender().getId().equals(user.getId())) {
            throw new AccessDeniedException("That invite isn't yours.");
        }
        // Read-time expiry seam: an untouched PENDING invite that's past its
        // window is really EXPIRED — flip it (same as the landing) so it counts
        // as settled and can be hidden.
        if (invite.getStatus() == InviteStatus.PENDING && invite.isExpired()) {
            invite.setStatus(InviteStatus.EXPIRED);
        }
        InviteStatus s = invite.getStatus();
        boolean settled = s == InviteStatus.ACCEPTED
                || s == InviteStatus.REJECTED
                || s == InviteStatus.EXPIRED;
        if (!settled) {
            throw new InvalidStateException(
                    "A pending invite can't be hidden while it's still active — the "
                            + "person can still accept it. It can be hidden once it's "
                            + "accepted, rejected, or expired.");
        }
        invite.setHidden(true);
        transactionInviteRepository.save(invite);
    }
}