package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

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
 * Direct tests for UserIdentifierResolver.resolveVerifiedSellerOrNull — the
 * four-gate eligibility predicate at the centre of the seller-by-identifier
 * feature. Search uses this exact predicate, so it must reject every seller
 * create would reject: wrong role, unverified KYC, disabled, or blocked. Also
 * proves case-insensitive email resolution and cross-format phone resolution.
 *
 * <p>persistUser is copied verbatim from UserServiceTest. @Transactional rolls
 * each test back.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class UserIdentifierResolverTest {

    @Autowired
    private UserIdentifierResolver resolver;

    @Autowired
    private UserRepository userRepository;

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

    // ── eligible cases ───────────────────────────────────────────────────────

    @Test
    @DisplayName("eligible seller resolves by email")
    void eligibleSeller_byEmail_resolves() {
        User seller = persistUser("elig-email@example.com", "+2348010001001", UserRole.SELLER);
        User resolved = resolver.resolveVerifiedSellerOrNull("elig-email@example.com");
        assertNotNull(resolved, "An eligible seller must resolve by email");
        assertEquals(seller.getId(), resolved.getId());
    }

    @Test
    @DisplayName("eligible seller resolves by local-format phone against canonical storage")
    void eligibleSeller_byCrossFormatPhone_resolves() {
        User seller = persistUser("elig-phone@example.com", "+2348010001002", UserRole.SELLER);
        // Stored +234...; resolve by the 0... spelling of the same number.
        User resolved = resolver.resolveVerifiedSellerOrNull("08010001002");
        assertNotNull(resolved, "Local-format phone must resolve the canonical-stored seller");
        assertEquals(seller.getId(), resolved.getId());
    }

    @Test
    @DisplayName("mixed-case email resolves the lowercase-stored seller (email-lowercase proof)")
    void mixedCaseEmail_resolvesSeller() {
        // register() stores emails lowercase; the resolver lowercases the lookup.
        User seller = persistUser("mixedcase-seller@example.com", "+2348010001003", UserRole.SELLER);
        User resolved = resolver.resolveVerifiedSellerOrNull("MixedCase-Seller@Example.COM");
        assertNotNull(resolved, "Mixed-case email must resolve the lowercase-stored seller");
        assertEquals(seller.getId(), resolved.getId(),
                "Reverting the resolver's toLowerCase would miss this row");
    }

    // ── each gate rejects to null ────────────────────────────────────────────

    @Test
    @DisplayName("gate: a non-seller (buyer) resolves to null")
    void nonSeller_resolvesNull() {
        persistUser("gate-buyer@example.com", "+2348010001004", UserRole.BUYER);
        assertNull(resolver.resolveVerifiedSellerOrNull("gate-buyer@example.com"),
                "A buyer-role user is not a verified seller");
    }

    @Test
    @DisplayName("gate: an unverified seller resolves to null")
    void unverifiedSeller_resolvesNull() {
        User seller = persistUser("gate-unverified@example.com", "+2348010001005", UserRole.SELLER);
        seller.setKycStatus(KycStatus.PENDING);
        userRepository.save(seller);
        assertNull(resolver.resolveVerifiedSellerOrNull("gate-unverified@example.com"),
                "A seller whose KYC is not VERIFIED must not resolve");
    }

    @Test
    @DisplayName("gate: a disabled seller resolves to null")
    void disabledSeller_resolvesNull() {
        User seller = persistUser("gate-disabled@example.com", "+2348010001006", UserRole.SELLER);
        seller.setEnabled(false);
        userRepository.save(seller);
        assertNull(resolver.resolveVerifiedSellerOrNull("gate-disabled@example.com"),
                "A disabled seller must not resolve");
    }

    @Test
    @DisplayName("gate: a blocked seller (future restrictedUntil) resolves to null")
    void blockedSeller_resolvesNull() {
        User seller = persistUser("gate-blocked@example.com", "+2348010001007", UserRole.SELLER);
        seller.setRestrictedUntil(Instant.now().plus(1, ChronoUnit.HOURS));
        userRepository.save(seller);
        assertNull(resolver.resolveVerifiedSellerOrNull("gate-blocked@example.com"),
                "A restricted (blocked) seller must not resolve");
    }

    @Test
    @DisplayName("gate: an unknown identifier resolves to null")
    void unknownIdentifier_resolvesNull() {
        assertNull(resolver.resolveVerifiedSellerOrNull("ghost@example.com"),
                "An identifier no user has must resolve to null");
    }
}