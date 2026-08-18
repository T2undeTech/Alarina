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
}