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

    /**
     * True if ANY return-logistics row carries this tracking number (no
     * exclusion). Used by TrackingNumberService when checking a forward number
     * against the return pool, and when checking a brand-new return record
     * (no id yet) against the return pool.
     */
    boolean existsByTrackingNumber(String trackingNumber);

    /**
     * True if some OTHER return-logistics row (a different id) carries this
     * tracking number. Used when re-shipping an existing return, so the row does
     * not clash with itself.
     */
    boolean existsByTrackingNumberAndIdNot(String trackingNumber, Long id);
}