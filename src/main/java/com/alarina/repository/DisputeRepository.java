package com.alarina.repository;

import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DisputeStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Data-access layer for {@link Dispute}.
 */
@Repository
public interface DisputeRepository extends JpaRepository<Dispute, Long> {

    /** All disputes raised against a transaction. */
    List<Dispute> findByTransaction(Transaction transaction);

    /** All disputes opened by a given user. */
    List<Dispute> findByRaisedBy(User raisedBy);

    /** All disputes in a given status — used by the admin queue. */
    List<Dispute> findByStatus(DisputeStatus status);
}