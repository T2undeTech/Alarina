package com.alarina.service;

import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import com.alarina.util.PhoneNumberCanonicalizer;
import java.util.Optional;
import org.springframework.stereotype.Service;

/**
 * Resolves an email-or-phone identifier to a single registered user, applying
 * the canonical E.164 phone rule so a number is matched however it was typed
 * (0..., +234..., with spaces). This is the ONE place that logic lives — both
 * the invite flow (recipient lookup) and the seller-by-identifier flow (seller
 * search + create-time re-resolve) call it, so the two can never drift.
 *
 * <p>Resolution is null-returning on both "blank input" and "no match": callers
 * that need to treat blank as an error (e.g. InviteService, where a blank
 * recipient is a malformed request) keep their own guard BEFORE calling here.
 * This keeps the resolver a pure lookup with no opinion on whether absence is
 * an error.
 */
@Service
public class UserIdentifierResolver {

    private final UserRepository userRepository;
    private final ModerationService moderationService;

    public UserIdentifierResolver(UserRepository userRepository,
                                  ModerationService moderationService) {
        this.userRepository = userRepository;
        this.moderationService = moderationService;
    }

    /**
     * The one registered user matching this identifier — email exact first,
     * then phone by canonical E.164 form — or null if the identifier is blank
     * or matches no one. Never throws on blank/absence (that's the caller's
     * policy to decide).
     */
    public User resolveOrNull(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return null;
        }
        String trimmed = identifier.trim();

        // Email is matched case-insensitively: register() stores it lowercase,
        // so we lowercase the lookup too. One place (here) so search, the
        // create-time re-resolve, and invite all match identically — lowercasing
        // at a caller instead would let one path find a seller another can't.
        Optional<User> byEmail = userRepository.findByEmail(trimmed.toLowerCase(java.util.Locale.ROOT));
        if (byEmail.isPresent()) return byEmail.get();

        // Phone lookup uses the canonical E.164 form, so a user stored as
        // +2348012345678 is found whether the caller passed that, 08012345678,
        // or a spaced form. tryCanonicalize returns null when the identifier
        // isn't a phone at all (e.g. an email that didn't match above) — then
        // there's no phone match to make, and we fall through.
        String canonicalPhone = PhoneNumberCanonicalizer.tryCanonicalize(trimmed);
        if (canonicalPhone != null) {
            Optional<User> byPhone = userRepository.findByPhoneNumber(canonicalPhone);
            if (byPhone.isPresent()) return byPhone.get();
        }
        return null;
    }

    /**
     * The one identifier-matched user who is eligible to be a seller in a NEW
     * transaction, or null. The eligibility bar is deliberately identical to
     * what TransactionValidationService.validateAll enforces on the seller at
     * create time — a verified, enabled, non-blocked SELLER — so a seller shown
     * by search is a seller create will accept (no confirm-then-fail drift). The
     * not-blocked check reuses the same ModerationService.currentlyBlockedReason
     * predicate validateNotBlocked uses, so the two cannot diverge.
     *
     * <p>Returns null (not a throw) for every disqualifier — non-seller,
     * unverified, disabled, blocked, or unknown — so the search endpoint reveals
     * only "found / not found" and never why, and cannot be used to probe a
     * user's role or moderation state.
     */
    public User resolveVerifiedSellerOrNull(String identifier) {
        User user = resolveOrNull(identifier);
        if (user == null) return null;
        if (user.getRole() != UserRole.SELLER) return null;
        if (user.getKycStatus() != KycStatus.VERIFIED) return null;
        if (!user.isEnabled()) return null;
        if (moderationService.currentlyBlockedReason(user) != null) return null;
        return user;
    }
}