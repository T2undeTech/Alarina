package com.alarina.repository;

import com.alarina.model.entity.EvidenceFile;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EvidenceFileRepository extends JpaRepository<EvidenceFile, Long> {

    /** All evidence on a return, oldest first — the admin's review order. */
    List<EvidenceFile> findByReturnRequestIdOrderByUploadedAtAsc(Long returnRequestId);

    /**
     * Same list with the uploader JOIN-FETCHed — required for template access
     * to uploadedBy.fullName under open-in-view=false (lazy-init discipline).
     */
    @Query("select e from EvidenceFile e join fetch e.uploadedBy "
            + "where e.returnRequest.id = :returnId order by e.uploadedAt asc")
    List<EvidenceFile> findWithUploaderByReturnRequestId(@Param("returnId") Long returnId);

    /** Per-party cap check (max files one user may attach to one return). */
    long countByReturnRequestIdAndUploadedById(Long returnRequestId, Long userId);
}