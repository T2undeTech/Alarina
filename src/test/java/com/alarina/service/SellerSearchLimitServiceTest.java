package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * Unit tests for the seller-search wrong-attempt lockout — the threshold logic
 * (warn at 9, block at 10, reset on block, reset on success) proven in isolation
 * before the search endpoint (Layer 4) wraps it. Threshold code is off-by-one
 * habitat, so each transition is asserted exactly.
 *
 * <p>@Transactional rolls each test back.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SellerSearchLimitServiceTest {

    @Autowired
    private SellerSearchLimitService limitService;

    @Autowired
    private UserRepository userRepository;

    /**
     * A persisted BUYER. Fixture setter sequence is copied verbatim from
     * UserServiceTest.persistUser (proven across prior green suites); only the
     * email/phone are fixed to a single unique buyer for this test class.
     */
    private User persistBuyer() {
        User u = new User();
        u.setEmail("limit-buyer@example.com");
        u.setFullName("Test User");
        u.setPasswordHash("$2a$12$abcdefghijklmnopqrstuvABCDEFGHIJKLMNOPQRSTUVWXYZ0123");
        u.setRole(UserRole.BUYER);
        u.setKycStatus(KycStatus.VERIFIED);
        u.setEnabled(true);
        u.setPhoneNumber("+2348010000009");
        return userRepository.save(u);
    }

    private User reload(Long id) {
        return userRepository.findById(id).orElseThrow();
    }

    @Test
    @DisplayName("First wrong attempt: COUNTED, count becomes 1")
    void firstWrongAttempt_counted() {
        User buyer = persistBuyer();
        SellerSearchLimitService.Outcome outcome = limitService.recordWrongAttempt(buyer);
        assertEquals(SellerSearchLimitService.Outcome.COUNTED, outcome);
        assertEquals(1, reload(buyer.getId()).getSellerSearchWrongCount());
    }

    @Test
    @DisplayName("The 9th wrong attempt returns WARNING (one attempt left)")
    void ninthWrongAttempt_warns() {
        User buyer = persistBuyer();
        SellerSearchLimitService.Outcome outcome = null;
        for (int i = 0; i < 9; i++) {
            outcome = limitService.recordWrongAttempt(buyer);
        }
        assertEquals(SellerSearchLimitService.Outcome.WARNING, outcome,
                "The 9th attempt is the warning point");
        assertEquals(9, reload(buyer.getId()).getSellerSearchWrongCount());
        assertNull(reload(buyer.getId()).getSellerSearchBlockedUntil(),
                "Not blocked yet at 9");
    }

    @Test
    @DisplayName("The 10th wrong attempt BLOCKS: ~24h future timestamp, count reset to 0")
    void tenthWrongAttempt_blocks() {
        User buyer = persistBuyer();
        SellerSearchLimitService.Outcome outcome = null;
        for (int i = 0; i < 10; i++) {
            outcome = limitService.recordWrongAttempt(buyer);
        }
        assertEquals(SellerSearchLimitService.Outcome.BLOCKED, outcome,
                "The 10th attempt trips the block");
        User reloaded = reload(buyer.getId());
        assertNotNull(reloaded.getSellerSearchBlockedUntil(), "Block timestamp set");
        assertEquals(0, reloaded.getSellerSearchWrongCount(),
                "Count reset to 0 on block, so a clean slate after the block lifts");

        // The block is ~24h out (allow a wide window for test execution time).
        Instant expected = Instant.now().plus(24, ChronoUnit.HOURS);
        long minutesApart = Math.abs(
                ChronoUnit.MINUTES.between(reloaded.getSellerSearchBlockedUntil(), expected));
        assertTrue(minutesApart < 5,
                "Block should be roughly 24h out; was " + minutesApart + " minutes off");
    }

    @Test
    @DisplayName("isBlocked is true while blockedUntil is in the future, false once it passes")
    void isBlocked_reflectsTimestamp() {
        User buyer = persistBuyer();

        buyer.setSellerSearchBlockedUntil(Instant.now().plus(1, ChronoUnit.HOURS));
        userRepository.save(buyer);
        assertTrue(limitService.isBlocked(reload(buyer.getId())),
                "Blocked while the deadline is in the future");

        buyer.setSellerSearchBlockedUntil(Instant.now().minus(1, ChronoUnit.HOURS));
        userRepository.save(buyer);
        assertFalse(limitService.isBlocked(reload(buyer.getId())),
                "Not blocked once the deadline has passed");
    }

    @Test
    @DisplayName("A successful find resets the wrong-attempt count to 0")
    void recordSuccess_resetsCount() {
        User buyer = persistBuyer();
        limitService.recordWrongAttempt(buyer);
        limitService.recordWrongAttempt(buyer);
        assertEquals(2, reload(buyer.getId()).getSellerSearchWrongCount());

        limitService.recordSuccess(buyer);
        assertEquals(0, reload(buyer.getId()).getSellerSearchWrongCount(),
                "A success clears the tally");
    }
}