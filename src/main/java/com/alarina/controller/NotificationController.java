package com.alarina.controller;

import com.alarina.model.entity.Notification;
import com.alarina.model.entity.User;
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

import java.security.Principal;
import java.util.List;

/**
 * Controls the notifications inbox page and AJAX mark-as-read endpoint.
 *
 *  GET  /notifications            → renders common/notifications.html
 *  POST /notifications/{id}/read  → marks one notification read; returns 200
 *
 * The mark-as-read endpoint is called via fetch() from the notifications page
 * JavaScript so the user does not see a full page reload.
 */
@Controller
@RequestMapping("/notifications")
public class NotificationController {

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;

    // Explicit constructor (no @RequiredArgsConstructor).
    public NotificationController(NotificationRepository notificationRepository,
                                  UserRepository userRepository) {
        this.notificationRepository = notificationRepository;
        this.userRepository         = userRepository;
    }

    /** Displays all notifications for the logged-in user. */
    @GetMapping("")
    public String showNotifications(Model model, Principal principal) {
        User user = userRepository.findByEmail(principal.getName())
                .orElseThrow(() -> new IllegalStateException(
                        "Authenticated user not found: " + principal.getName()));

        List<Notification> notifications =
                notificationRepository.findByUserOrderByCreatedAtDesc(user);

        // After visiting the inbox, the bell badge shows 0 unread for this render.
        // (Per-row read state is still managed individually via the AJAX endpoint.)
        long unreadCount = notificationRepository.countByUserAndIsRead(user, false);

        model.addAttribute("notifications", notifications);
        model.addAttribute("user",          user);
        model.addAttribute("unreadCount",   unreadCount);
        return "common/notifications";
    }

    /**
     * Marks a single notification as read.
     * Called by the notifications page JavaScript via fetch() POST.
     * Returns HTTP 200 with body "marked" — no page reload required.
     * Silently no-ops if the notification belongs to a different user (ownership check).
     */
    @PostMapping("/{id}/read")
    @ResponseBody
    public ResponseEntity<String> markRead(@PathVariable Long id, Principal principal) {
        notificationRepository.findById(id).ifPresent(n -> {
            if (n.getUser().getEmail().equals(principal.getName())) {
                n.setRead(true);                  // Lombok-generated setter on field isRead
                notificationRepository.save(n);
            }
        });
        return ResponseEntity.ok("marked");
    }
}