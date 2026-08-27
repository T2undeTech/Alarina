package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.controller.dto.RegisterRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-backed integration tests for UserService registration and profile
 * uniqueness — specifically the phone-number uniqueness guards added alongside
 * the uk_users_phone database constraint.
 *
 * <p>These are the first direct tests of UserService.register and
 * updateOwnProfile. They run against the in-memory H2 database (real
 * UserRepository, real save), so the uk_users_phone unique constraint is live:
 * the service guards under test fire BEFORE the database constraint would, and
 * return a friendly EntityValidationException instead of a raw
 * DataIntegrityViolation.
 *
 * <p>Phone numbers here are set EXPLICITLY (not derived from email.hashCode()
 * as the fixtures in some other tests do), because these tests turn on phone
 * numbers being deliberately the same or deliberately different — that intent
 * must be readable and must not depend on hash distribution.
 *
 * <p>Seeded phones are CANONICAL (+234...), matching post-migration reality
 * where no stored row is local-format. The values SUBMITTED to register /
 * updateOwnProfile are deliberately LOCAL (0...) spellings, so each test
 * exercises the canonicaliser — a local submission must resolve to the
 * canonical stored row (uniqueness) and be stored canonical.
 *
 * <p>@Transactional rolls each test back.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class UserServiceTest {

    @Autowired
    private UserService userService;

    @Autowired
    private UserRepository userRepository;

    /**
     * Persist a user with an EXPLICIT phone number. Mirrors the fixture shape
     * used across the service tests, but parameterises phone so a test can make
     * two users share a number (the duplicate case) or hold distinct numbers.
     */
    private User persistUser(String email, String phone, UserRole role) {
        User u = new User();
        u.setEmail(email);
        u.setFullName("Test User");
        u.setPasswordHash("$2a$12$abcdefghijklmnopqrstuvABCDEFGHIJKLMNOPQRSTUVWXYZ0123");
        u.setRole(role);
        u.setKycStatus(KycStatus.VERIFIED);
        u.setEnabled(true);
        u.setPhoneNumber(phone);
        return userRepository.save(u);
    }

    // ── 1. Duplicate phone at registration is rejected with a friendly message ──

    @Test
    @DisplayName("register: a second account with the same phone in a DIFFERENT format (local 0... vs stored +234...) is still rejected — canonicalised before the uniqueness check")
    void register_withDuplicatePhone_isRejectedWithFriendlyMessage() {
        // An existing account already holds this phone number.
        persistUser("existing-seller@example.com", "+2348011112222", UserRole.SELLER);
        long countBefore = userRepository.count();

        // A new registration reuses the SAME phone with a DIFFERENT email.
        RegisterRequest request = new RegisterRequest(
                "new-buyer@example.com",
                "Password123!",
                "New Buyer",
                "08011112222",
                UserRole.BUYER);

        EntityValidationException ex = assertThrows(
                EntityValidationException.class,
                () -> userService.register(request));

        // The message names the phone-number rule, matching the email wording.
        assertTrue(ex.getMessage().contains("phone number"),
                "Message should mention 'phone number': " + ex.getMessage());
        assertTrue(ex.getMessage().contains("already exists"),
                "Message should say 'already exists': " + ex.getMessage());

        // No second account was created.
        assertEquals(countBefore, userRepository.count(),
                "No new user should be persisted when the phone is a duplicate");
        assertFalse(userRepository.existsByEmail("new-buyer@example.com"),
                "The rejected registration must not have created an account");
    }

    // ── 2. Profile save with an UNCHANGED phone succeeds (self-exclusion) ──

    @Test
    @DisplayName("updateOwnProfile: saving with the caller's own unchanged phone succeeds — not rejected as a duplicate of their own row")
    void updateOwnProfile_withUnchangedPhone_succeeds() {
        User user = persistUser("owner@example.com", "+2348033334444", UserRole.SELLER);

        // Save the profile with the SAME phone the user already has (name changed).
        User saved = userService.updateOwnProfile(user.getId(), "Updated Name", "08033334444");

        assertEquals("Updated Name", saved.getFullName(),
                "The name change should be saved");
        assertEquals("+2348033334444", saved.getPhoneNumber(),
                "The phone should be stored canonical, with no duplicate-of-self rejection");
    }

    // ── 3. Profile change TO another account's phone is rejected (guard fires) ──

    @Test
    @DisplayName("updateOwnProfile: changing to a phone already held by another account is rejected, and the caller's stored phone is left unchanged")
    void updateOwnProfile_changingToAnothersPhone_isRejected() {
        // Two distinct accounts with two distinct phones.
        persistUser("other-owner@example.com", "+2348055556666", UserRole.SELLER);
        User caller = persistUser("caller@example.com", "+2348077778888", UserRole.BUYER);

        // The caller tries to change their phone to the OTHER account's number.
        EntityValidationException ex = assertThrows(
                EntityValidationException.class,
                () -> userService.updateOwnProfile(caller.getId(), "Caller Name", "08055556666"));

        assertTrue(ex.getMessage().contains("phone number"),
                "Message should mention 'phone number': " + ex.getMessage());
        assertTrue(ex.getMessage().contains("already exists"),
                "Message should say 'already exists': " + ex.getMessage());

        // The caller's stored phone must be untouched — the rejected change
        // must not have partially applied.
        User reloaded = userRepository.findById(caller.getId()).orElseThrow();
        assertEquals("+2348077778888", reloaded.getPhoneNumber(),
                "The caller's original phone must remain after a rejected change");
    }
}



