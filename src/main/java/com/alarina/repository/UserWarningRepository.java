package com.alarina.repository;

import com.alarina.model.entity.User;
import com.alarina.model.entity.UserWarning;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Data-access layer for {@link UserWarning}.
 */
@Repository
public interface UserWarningRepository extends JpaRepository<UserWarning, Long> {

    /** A user's warnings, newest first — for their moderation history. */
    @EntityGraph(attributePaths = {"issuedBy"})
    List<UserWarning> findByUserOrderByCreatedAtDesc(User user);

    /** How many warnings a user has received (for the User Management summary). */
    long countByUser(User user);
}