package com.alarina.repository;

import com.alarina.model.entity.ReturnLogistics;
import com.alarina.model.entity.ReturnRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

/**
 * Data-access layer for {@link ReturnLogistics}.
 */
@Repository
public interface ReturnLogisticsRepository extends JpaRepository<ReturnLogistics, Long> {

    /** The logistics record for a given return request. */
    Optional<ReturnLogistics> findByReturnRequest(ReturnRequest returnRequest);

    /** The logistics record by the return request's id directly. */
    Optional<ReturnLogistics> findByReturnRequestId(Long returnRequestId);
}