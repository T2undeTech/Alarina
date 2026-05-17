package com.alarina.repository;

import com.alarina.model.entity.Notification;
import com.alarina.model.entity.User;
import com.alarina.model.enums.NotificationStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Data-access layer for {@link Notification}.
 */
@Repository
public interface NotificationRepository extends JpaRepository<Notification, Long> {

    /** All notifications for a recipient — used to build their inbox. */
    List<Notification> findByRecipient(User recipient);

    /** All notifications in a given status — e.g. PENDING ones to send. */
    List<Notification> findByStatus(NotificationStatus status);

    /** Add an unread-count for notification */
    long countByRecipientAndStatusNot(User recipient, NotificationStatus status);
}