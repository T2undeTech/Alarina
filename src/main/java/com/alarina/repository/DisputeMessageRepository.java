package com.alarina.repository;

import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.DisputeMessage;
import java.util.List;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

public interface DisputeMessageRepository extends JpaRepository<DisputeMessage, Long> {

    /**
     * All messages for a dispute, oldest first, with the sender eagerly loaded
     * so the thread renders under open-in-view=false.
     */
    @EntityGraph(attributePaths = "sender")
    List<DisputeMessage> findByDisputeOrderByCreatedAtAsc(Dispute dispute);
}