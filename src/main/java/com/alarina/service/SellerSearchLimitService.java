package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.User;
import com.alarina.repository.UserRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Rate-abuse guard for the seller-by-identifier search — the "wrong attempts"
 * half of the two-part limit (the other half, a 10/hour total ceiling, is a
 * Bucket4j token bucket in the search endpoint). This half is DB-backed on the
 * user row so a block survives a restart: a fixed 24h lockout that a restart
 * silently cleared would not be a real lockout.
 *
 * <p>Two user-row fields are the single source of truth (no event log, mirroring
 * how moderation state derives from its timestamps): sellerSearchWrongCount (a
 * running tally of well-formed searches that matched no eligible seller) and
 * sellerSearchBlockedUntil (when the block lifts). "Currently blocked" is
 * blockedUntil in the future — a passed deadline no longer blocks and needs no
 * cleanup.
 *
 * <p>Rules: a well-formed-but-no-seller search increments the count; at the 10th
 * it sets a 24h block and resets the count; the 9th returns a "one attempt left"
 * warning so the buyer can course-correct (e.g. send an invite instead). A
 * successful find resets the count. MALFORMED input never reaches here — a typo
 * is not a probe — so it neither counts nor blocks; the caller handles that
 * before consulting this service.
 *
 * <p>The endpoint's fixed check order (block → ceiling token → resolve) means a
 * blocked buyer never reaches recordWrongAttempt and never burns a ceiling token.
 */
@Service
public class SellerSearchLimitService {

    static final int WARN_AT = 9;
    static final int BLOCK_AT = 10;
    static final int BLOCK_HOURS = 24;

    private final UserRepository userRepository;

    public SellerSearchLimitService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    /** True if this buyer is currently inside a seller-search block. */
    public boolean isBlocked(User buyer) {
        Instant until = buyer.getSellerSearchBlockedUntil();
        return until != null && until.isAfter(Instant.now());
    }

    /** When the current block lifts (for the message), or null if not blocked. */
    public Instant blockedUntil(User buyer) {
        return isBlocked(buyer) ? buyer.getSellerSearchBlockedUntil() : null;
    }

    /**
     * Record one well-formed search that matched no eligible seller, and report
     * what the buyer should be told. Increments the count; at BLOCK_AT sets the
     * 24h block and resets the count to 0; returns WARNING on the attempt that
     * leaves exactly one before the block. Persists the change on the user row.
     */
    @Transactional
    public Outcome recordWrongAttempt(User buyer) {
        User managed = userRepository.findById(buyer.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "Buyer not found: " + buyer.getId()));
        int count = managed.getSellerSearchWrongCount() == null
                ? 0 : managed.getSellerSearchWrongCount();
        count += 1;

        if (count >= BLOCK_AT) {
            managed.setSellerSearchBlockedUntil(
                    Instant.now().plus(BLOCK_HOURS, ChronoUnit.HOURS));
            managed.setSellerSearchWrongCount(0);
            userRepository.save(managed);
            return Outcome.BLOCKED;
        }

        managed.setSellerSearchWrongCount(count);
        userRepository.save(managed);
        return count == WARN_AT ? Outcome.WARNING : Outcome.COUNTED;
    }

    /** Record a successful find: clears the wrong-attempt tally. */
    @Transactional
    public void recordSuccess(User buyer) {
        User managed = userRepository.findById(buyer.getId())
                .orElseThrow(() -> new EntityValidationException(
                        "Buyer not found: " + buyer.getId()));
        if (managed.getSellerSearchWrongCount() != null
                && managed.getSellerSearchWrongCount() != 0) {
            managed.setSellerSearchWrongCount(0);
            userRepository.save(managed);
        }
    }

    /** What the endpoint should tell the buyer after a wrong attempt. */
    public enum Outcome {
        /** Counted, nothing to say beyond "no seller found". */
        COUNTED,
        /** One attempt left before the 24h block — warn the buyer. */
        WARNING,
        /** This attempt tripped the block; the buyer is now locked out 24h. */
        BLOCKED
    }
}