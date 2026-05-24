package com.alarina.controller;

import com.alarina.model.entity.Notification;
import com.alarina.model.entity.User;
import com.alarina.model.enums.NotificationStatus;
import com.alarina.repository.NotificationRepository;
import com.alarina.repository.UserRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.transaction.annotation.Transactional;

import java.security.Principal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * Controls the notifications inbox page and AJAX mark-as-read endpoint.
 *
 *  GET  /notifications            → renders common/notifications.html
 *  POST /notifications/{id}/read  → marks one notification status=READ; returns 200
 *
 * Adapted to the actual Notification entity in this codebase:
 *  - field 'recipient' (not 'user') with accessor getRecipient()
 *  - read/unread expressed as NotificationStatus enum + readAt Instant timestamp
 *    (READ = read; anything else = unread)
 *  - primary key field 'id' (not 'notificationId')
 */
@Controller
@RequestMapping("/notifications")
public class NotificationController {

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;

    public NotificationController(NotificationRepository notificationRepository,
                                  UserRepository userRepository) {
        this.notificationRepository = notificationRepository;
        this.userRepository         = userRepository;
    }

    /** Displays all notifications for the logged-in user, newest first. */
    @GetMapping("")
    public String showNotifications(Model model, Principal principal) {
        User user = userRepository.findByEmail(principal.getName())
                .orElseThrow(() -> new IllegalStateException(
                        "Authenticated user not found: " + principal.getName()));

        // findByRecipient does not order on the DB side — sort by createdAt desc
        // in Java. A single user's notification list is bounded, so in-memory
        // sorting is fine here.
        List<Notification> notifications = notificationRepository.findByRecipient(user)
                .stream()
                .sorted(Comparator.comparing(Notification::getCreatedAt).reversed())
                .toList();

        // "Unread" = any status other than READ (covers PENDING, SENT, FAILED).
        long unreadCount = notificationRepository
                .countByRecipientAndStatusNot(user, NotificationStatus.READ);

        model.addAttribute("notifications", notifications);
        model.addAttribute("user",          user);
        model.addAttribute("unreadCount",   unreadCount);
        return "common/notifications";
    }

    /**
     * Marks a single notification as read.
     * Called from notifications.html JavaScript via fetch() POST.
     * Returns HTTP 200 with body "marked" — no page reload required.
     * Silently no-ops if the notification belongs to a different user.
     */
    @PostMapping("/{id}/read")
    @ResponseBody
    @Transactional
    public ResponseEntity<String> markRead(@PathVariable Long id, Principal principal) {
        notificationRepository.findById(id).ifPresent(n -> {
            if (n.getRecipient().getEmail().equals(principal.getName())) {
                n.setStatus(NotificationStatus.READ);
                n.setReadAt(Instant.now());
                notificationRepository.save(n);
            }
        });
        return ResponseEntity.ok("marked");
    }
}