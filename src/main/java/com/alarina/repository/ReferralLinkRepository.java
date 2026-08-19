package com.alarina.repository;

import com.alarina.model.entity.ReferralLink;
import com.alarina.model.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link ReferralLink}.
 */
@Repository
public interface ReferralLinkRepository extends JpaRepository<ReferralLink, Long> {

    /** Look up an invite link by its token — used when someone opens the URL. */
    Optional<ReferralLink> findByToken(String token);

    /** All invite links created by a given user. */
    List<ReferralLink> findByInviter(User inviter);

    /** A user's referral links, newest first — for their Refer-a-friend page. */
    List<ReferralLink> findByInviterOrderByCreatedAtDesc(User inviter);

    /**
     * A user's VISIBLE referral links, newest first — hidden ones excluded.
     * (hidden IS NULL OR hidden = false) so pre-column rows (NULL) and
     * explicitly-unhidden rows both show; only hidden = true is filtered out.
     */
    @org.springframework.data.jpa.repository.Query(
            "SELECT r FROM ReferralLink r WHERE r.inviter = :inviter "
                    + "AND (r.hidden IS NULL OR r.hidden = false) "
                    + "ORDER BY r.createdAt DESC")
    List<ReferralLink> findVisibleByInviter(
            @org.springframework.data.repository.query.Param("inviter") User inviter);
}