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