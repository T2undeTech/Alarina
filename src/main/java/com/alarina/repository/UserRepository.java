package com.alarina.repository;

import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import com.alarina.model.enums.UserRole;

import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link User}.
 *
 * <p>By extending JpaRepository&lt;User, Long&gt; this interface inherits
 * a full set of CRUD methods for free — save, findById, findAll, delete,
 * count, and many more — with no implementation needed. Spring Data JPA
 * generates the implementing class at runtime.
 *
 * <p>The two methods declared below are "derived queries": Spring Data
 * parses the method name and generates the SQL. findByEmail becomes
 * "SELECT * FROM users WHERE email = ?". No SQL is written by hand.
 */
@Repository
public interface UserRepository extends JpaRepository<User, Long> {

    /**
     * Find a user by their login email. Returns an Optional because the
     * email may not exist — the caller must handle the empty case.
     */
    Optional<User> findByEmail(String email);

    /**
     * Find a user by their phone number — used by InviteService to
     * resolve recipients invited by phone instead of email.
     */
    Optional<User> findByPhoneNumber(String phoneNumber);

    /**
     * Check whether an account already exists with this email — used by
     * the registration service to reject duplicate sign-ups.
     */
    boolean existsByEmail(String email);

    boolean existsByPhoneNumber(String phoneNumber);

    /**
     * Retrieves a list of users filtered by their KYC status.
     *
     * @param status the KYC status to filter users by
     * @return a list of users matching the given KYC status
     */
    List<User> findByKycStatus(KycStatus status);


    /**
     * Find every user holding a given role, regardless of KYC state —
     * used by admin tooling and the statistics dashboard to list all
     * sellers, all buyers, or all admins without further filtering.
     */
    List<User> findByRole(UserRole role);

    /**
     * True if any account holds the given role. Used by DataInitializer
     * to decide whether an administrator needs seeding - the check is on
     * the role rather than a specific email, because an admin can change
     * their own email address.
     */
    boolean existsByRole(UserRole role);


    /**
     * Find every user with a given role whose KYC is in a given state.
     * Used by the buyer transaction form to populate the seller dropdown
     * with only sellers eligible to participate (UserRole.SELLER paired
     * with KycStatus.VERIFIED), and reusable by any future feature that
     * needs the same role-plus-KYC narrowing.
     */
    List<User> findByRoleAndKycStatus(UserRole role, KycStatus kycStatus);
}