package com.alarina.repository;

import com.alarina.model.entity.AuditLog;
import com.alarina.model.entity.User;
import com.alarina.model.enums.AuditAction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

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
}