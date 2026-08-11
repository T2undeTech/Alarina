package com.alarina.repository;

import com.alarina.model.entity.AuditLog;
import com.alarina.model.entity.User;
import com.alarina.model.enums.AuditAction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Data-access layer for {@link AuditLog}.
 */
@Repository
public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

    /** All audit entries for a given actor. */
    List<AuditLog> findByActor(User actor);

    /** All audit entries of a given action category. */
    List<AuditLog> findByAction(AuditAction action);

    // Verification-failure rows for one transaction/return, newest first — the
    // admin queue shows these (IP/user-agent) as the identity-check context
    // when deciding whether to reset a locked code.
    List<AuditLog> findByTargetReferenceAndActionOrderByCreatedAtDesc(
            String targetReference, AuditAction action);

    /**
     * Audit rows record that an event happened, independently of whether
     * the operation around them succeeds. REQUIRES_NEW commits each row
     * in its own transaction, so a wrong-attempt record survives the
     * rollback of the business transaction that produced it. Placed here
     * rather than on AuditService so the commit happens inside the
     * repository call - and therefore inside AuditService's never-throws
     * catch block. With no surrounding transaction (login handlers, the
     * startup seeder) REQUIRES_NEW simply opens one, exactly as before -
     * those writers are unaffected.
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    <S extends AuditLog> S save(S entity);
}