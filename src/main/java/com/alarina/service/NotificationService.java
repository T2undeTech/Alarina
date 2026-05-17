package com.alarina.service;

import com.alarina.model.entity.Notification;
import com.alarina.model.entity.User;
import com.alarina.model.enums.NotificationChannel;
import com.alarina.model.enums.NotificationStatus;
import com.alarina.repository.NotificationRepository;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final NotificationRepository notificationRepository;
    private final JavaMailSender mailSender;

    @Value("${alarina.mail.from}")
    private String fromAddress;

    public NotificationService(NotificationRepository notificationRepository,
                               JavaMailSender mailSender) {
        this.notificationRepository = notificationRepository;
        this.mailSender = mailSender;
    }

    // ── In-app only ──────────────────────────────────────────────────────

    /**
     * Persists an in-app notification. Synchronous — the row is written
     * inside the caller's transaction. No email sent.
     */
    @Transactional
    public Notification createInAppNotification(User recipient, String title, String body) {
        Notification n = new Notification();
        n.setRecipient(recipient);
        n.setTitle(title);
        n.setBody(body);
        n.setChannel(NotificationChannel.IN_APP);
        n.setStatus(NotificationStatus.SENT);
        n.setSentAt(Instant.now());
        // createdAt / updatedAt set by Notification.@PrePersist
        return notificationRepository.save(n);
    }

    // ── In-app + email (email is async, failure-tolerant) ────────────────

    /**
     * Persists an in-app notification synchronously, then fires an email
     * asynchronously. If the email send fails (no SMTP, network issue,
     * bad address), the failure is logged but the calling transaction
     * is NOT rolled back — the in-app record still exists.
     */
    @Transactional
    public Notification createInAppAndEmailNotification(User recipient, String title, String body) {
        Notification n = createInAppNotification(recipient, title, body);
        sendEmailAsync(recipient, title, body);
        return n;
    }

    @Async("notificationTaskExecutor")
    public void sendEmailAsync(User recipient, String title, String body) {
        try {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromAddress);
            message.setTo(recipient.getEmail());
            message.setSubject(title);
            message.setText(body);
            mailSender.send(message);
            log.info("Sent email to {} - subject: [{}]", recipient.getEmail(), title);
        } catch (MailException e) {
            // SMTP failures must NOT break the originating business operation.
            // Log and move on; in-app notification has already been saved.
            log.warn("Email send failed for recipient {} - subject [{}]: {}",
                    recipient.getEmail(), title, e.getMessage());
        }
    }

    // ── Read-state management ────────────────────────────────────────────

    /**
     * Marks a notification as read. Verifies the caller owns the
     * notification — refuses to mark another user's notifications.
     */
    @Transactional
    public Notification markAsRead(Long notificationId, User reader) {
        Notification n = notificationRepository.findById(notificationId)
                .orElseThrow(() -> new IllegalArgumentException(
                        "Notification not found: " + notificationId));

        if (!n.getRecipient().getId().equals(reader.getId())) {
            throw new SecurityException(
                    "User " + reader.getId() + " cannot mark notification "
                            + notificationId + " - not the recipient");
        }

        if (n.getStatus() != NotificationStatus.READ) {
            n.setStatus(NotificationStatus.READ);
            n.setReadAt(Instant.now());
            // updatedAt set by Notification.@PreUpdate
        }
        return n;
    }

    // ── Queries ──────────────────────────────────────────────────────────

    public List<Notification> findForRecipient(User recipient) {
        return notificationRepository.findByRecipient(recipient);
    }

    public long countUnreadForRecipient(User recipient) {
        return notificationRepository.countByRecipientAndStatusNot(
                recipient, NotificationStatus.READ);
    }
}