package com.alarina.repository;

import com.alarina.model.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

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
     * Check whether an account already exists with this email — used by
     * the registration service to reject duplicate sign-ups.
     */
    boolean existsByEmail(String email);
}