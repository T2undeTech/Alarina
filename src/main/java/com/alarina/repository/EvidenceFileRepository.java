package com.alarina.repository;

import com.alarina.model.entity.EvidenceFile;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EvidenceFileRepository extends JpaRepository<EvidenceFile, Long> {

    /** All evidence on a return, oldest first — the admin's review order. */
    List<EvidenceFile> findByReturnRequestIdOrderByUploadedAtAsc(Long returnRequestId);

    /** Per-party cap check (max files one user may attach to one return). */
    long countByReturnRequestIdAndUploadedById(Long returnRequestId, Long userId);
}