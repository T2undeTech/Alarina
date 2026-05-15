package com.alarina.repository;

import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.enums.ReturnStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link ReturnRequest}.
 */
@Repository
public interface ReturnRequestRepository extends JpaRepository<ReturnRequest, Long> {

    /** The return request(s) for a transaction. */
    List<ReturnRequest> findByTransaction(Transaction transaction);

    /** All return requests in a given status. */
    List<ReturnRequest> findByStatus(ReturnStatus status);
}