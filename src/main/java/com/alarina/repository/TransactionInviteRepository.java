package com.alarina.repository;

import com.alarina.model.entity.TransactionInvite;
import com.alarina.model.entity.User;
import com.alarina.model.enums.InviteStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface TransactionInviteRepository extends JpaRepository<TransactionInvite, Long> {

    /** Inbox query — by-recipient + by-status, newest first. */
    @EntityGraph(attributePaths = {"sender", "recipient"})
    List<TransactionInvite> findByRecipientAndStatusOrderByCreatedAtDesc(
            User recipient, InviteStatus status);

    /** All invites sent by a user, newest first. */
    @EntityGraph(attributePaths = {"sender", "recipient"})
    List<TransactionInvite> findBySenderOrderByCreatedAtDesc(User sender);

    /**
     * A user's VISIBLE sent invites, newest first — hidden ones excluded.
     * (hidden IS NULL OR hidden = false) so pre-column rows (NULL) and
     * explicitly-unhidden rows both show; only hidden = true is filtered out.
     * Same eager load as the unfiltered query above — the sent-invites template
     * reads inv.recipient for its badge, and open-in-view is off, so sender and
     * recipient must be fetched with the row.
     */
    @EntityGraph(attributePaths = {"sender", "recipient"})
    @org.springframework.data.jpa.repository.Query(
            "SELECT i FROM TransactionInvite i WHERE i.sender = :sender "
                    + "AND (i.hidden IS NULL OR i.hidden = false) "
                    + "ORDER BY i.createdAt DESC")
    List<TransactionInvite> findVisibleBySender(
            @org.springframework.data.repository.query.Param("sender") User sender);

    /** True if a transaction-invite already holds this token — the uniqueness
     *  check for token generation (separate namespace from referral links). */
    boolean existsByToken(String token);

    /** Resolve an invite by its shareable token, eagerly fetching both parties —
     *  the token landing page needs them. */
    @EntityGraph(attributePaths = {"sender", "recipient"})
    Optional<TransactionInvite> findByToken(String token);

    /** Override findById to eagerly fetch both parties — accept/reject flow needs them. */
    @EntityGraph(attributePaths = {"sender", "recipient"})
    @Override
    Optional<TransactionInvite> findById(Long id);
}