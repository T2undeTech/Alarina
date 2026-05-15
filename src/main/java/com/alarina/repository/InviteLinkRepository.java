package com.alarina.repository;

import com.alarina.model.entity.InviteLink;
import com.alarina.model.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link InviteLink}.
 */
@Repository
public interface InviteLinkRepository extends JpaRepository<InviteLink, Long> {

    /** Look up an invite link by its token — used when someone opens the URL. */
    Optional<InviteLink> findByToken(String token);

    /** All invite links created by a given user. */
    List<InviteLink> findByInviter(User inviter);
}