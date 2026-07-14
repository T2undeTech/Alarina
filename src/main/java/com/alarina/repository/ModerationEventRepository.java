package com.alarina.repository;

import com.alarina.model.entity.ModerationEvent;
import com.alarina.model.entity.User;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Data-access layer for {@link ModerationEvent} — the moderation history.
 */
@Repository
public interface ModerationEventRepository extends JpaRepository<ModerationEvent, Long> {

    /** A user's moderation events, newest first — for the User Management detail. */
    @EntityGraph(attributePaths = {"issuedBy"})
    List<ModerationEvent> findByUserOrderByCreatedAtDesc(User user);

    /** How many events a user has (for the User Management summary). */
    long countByUser(User user);
}