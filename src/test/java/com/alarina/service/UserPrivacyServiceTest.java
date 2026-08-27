package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

/**
 * Database-backed integration test for UserPrivacyService.eraseUserData — the
 * right-to-erasure (anonymisation) path.
 *
 * <p>Focus: erasing TWO different users must both succeed under the
 * uk_users_phone unique constraint. Before the fix, erasure wrote a fixed
 * constant phone placeholder ("+0000000000000") for every user, so the SECOND
 * erasure ever performed collided on the unique phone constraint and threw a
 * DataIntegrityViolation. The fix derives the placeholder from the user id,
 * making each tombstone unique. This test is the firing case: it fails if the
 * placeholder ever reverts to a constant.
 *
 * <p>Why the explicit flush: under @Transactional rollback, save() does not
 * flush and no JPQL runs here to trigger an auto-flush, so without an explicit
 * entityManager.flush() the erasure UPDATEs would never reach H2 and the unique
 * constraint would never be checked - the test would pass even with the bug
 * present. Flushing inside each lambda forces the write to the database, where
 * uk_users_phone is enforced, so a reverted constant placeholder throws at the
 * second flush and this test goes red.
 *
 * <p>eraseUserData is @PreAuthorize("hasRole('ADMIN')") and method security is
 * enabled (@EnableMethodSecurity), so the annotation fires on the @Autowired
 * bean. @WithMockUser(roles = "ADMIN") supplies the required authority (the
 * method takes userId as a parameter, not from the security context).
 *
 * <p>@Transactional rolls the test back.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class UserPrivacyServiceTest {

    @Autowired
    private UserPrivacyService userPrivacyService;

    @Autowired
    private UserRepository userRepository;

    @PersistenceContext
    private EntityManager entityManager;

    private User persistUser(String email, String phone) {
        User u = new User();
        u.setEmail(email);
        u.setFullName("Test User");
        u.setPasswordHash("$2a$12$abcdefghijklmnopqrstuvABCDEFGHIJKLMNOPQRSTUVWXYZ0123");
        u.setRole(UserRole.SELLER);
        u.setKycStatus(KycStatus.VERIFIED);
        u.setEnabled(true);
        u.setPhoneNumber(phone);
        return userRepository.save(u);
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    @DisplayName("eraseUserData: erasing two different users both succeed under the unique phone constraint, with distinct placeholders")
    void eraseUserData_twoUsers_bothSucceedWithDistinctPlaceholders() {
        User first = persistUser("first@example.com", "08011110001");
        User second = persistUser("second@example.com", "08011110002");

        // Erase both. flush() forces each erasure UPDATE to H2, where
        // uk_users_phone is checked - without it, the writes stay in the
        // persistence context and the constraint is never evaluated. The second
        // erasure is the one that used to collide on the fixed placeholder.
        User erasedFirst = assertDoesNotThrow(() -> {
            User u = userPrivacyService.eraseUserData(first.getId());
            entityManager.flush();
            return u;
        });
        User erasedSecond = assertDoesNotThrow(() -> {
            User u = userPrivacyService.eraseUserData(second.getId());
            entityManager.flush();
            return u;
        });

        // The placeholders must be distinct (this is what prevents the collision).
        assertNotEquals(erasedFirst.getPhoneNumber(), erasedSecond.getPhoneNumber(),
                "Erased users must get distinct phone placeholders, not a shared constant");

        // Both accounts must be disabled by erasure.
        assertFalse(erasedFirst.isEnabled(), "An erased user must be disabled");
        assertFalse(erasedSecond.isEnabled(), "An erased user must be disabled");
    }
}