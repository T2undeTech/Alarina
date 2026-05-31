package com.alarina.controller;

import com.alarina.model.entity.Notification;
import com.alarina.model.entity.User;
import com.alarina.model.enums.NotificationStatus;
import com.alarina.repository.NotificationRepository;
import com.alarina.repository.UserRepository;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.security.Principal;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/**
 * Notifications inbox.
 *
 *  GET  /notifications            → list (newest first)
 *  GET  /notifications/{id}       → full message; marks it read on open
 *  POST /notifications/{id}/delete→ delete one (returns to the inbox)
 *  POST /notifications/read-all   → mark every unread one read
 *
 * Read-state is the NotificationStatus enum (READ = read; anything else =
 * unread) plus the readAt timestamp. The navbar bell count comes from
 * GlobalModelAttributes, so it stays correct on every render once reads
 * are persisted here.
 */
@Controller
@RequestMapping("/notifications")
public class NotificationController {

    private final NotificationRepository notificationRepository;
    private final UserRepository userRepository;

    public NotificationController(NotificationRepository notificationRepository,
                                  UserRepository userRepository) {
        this.notificationRepository = notificationRepository;
        this.userRepository = userRepository;
    }

    /** Inbox: all of the user's notifications, newest first. */
    @GetMapping("")
    public String showNotifications(Model model, Principal principal) {
        User user = currentUser(principal);
        List<Notification> notifications = notificationRepository.findByRecipient(user)
                .stream()
                .sorted(Comparator.comparing(Notification::getCreatedAt).reversed())
                .toList();
        model.addAttribute("notifications", notifications);
        model.addAttribute("user", user);
        return "common/notifications";
    }

    /**
     * Opens one notification's full message and marks it read — the act of
     * opening IS reading. We also re-publish unreadCount here because
     * GlobalModelAttributes computed its value before this handler ran, so
     * without this the bell on THIS page would lag by one.
     */
    @GetMapping("/{id}")
    @Transactional
    public String viewNotification(@PathVariable Long id, Model model,
                                   Principal principal, RedirectAttributes flash) {
        User user = currentUser(principal);
        Notification n = notificationRepository.findById(id).orElse(null);
        if (n == null || !n.getRecipient().getId().equals(user.getId())) {
            flash.addFlashAttribute("errorMessage", "That notification could not be found.");
            return "redirect:/notifications";
        }
        if (n.getStatus() != NotificationStatus.READ) {
            n.setStatus(NotificationStatus.READ);
            n.setReadAt(Instant.now());
            notificationRepository.save(n);
        }
        model.addAttribute("notification", n);
        model.addAttribute("user", user);
        model.addAttribute("unreadCount",
                notificationRepository.countByRecipientAndStatusNot(user, NotificationStatus.READ));
        return "common/notification-detail";
    }

    /** Deletes one of the user's own notifications, then returns to the inbox. */
    @PostMapping("/{id}/delete")
    @Transactional
    public String deleteNotification(@PathVariable Long id, Principal principal,
                                     RedirectAttributes flash) {
        User user = currentUser(principal);
        Notification n = notificationRepository.findById(id).orElse(null);
        if (n != null && n.getRecipient().getId().equals(user.getId())) {
            notificationRepository.delete(n);
            flash.addFlashAttribute("successMessage", "Notification deleted.");
        } else {
            flash.addFlashAttribute("errorMessage", "That notification could not be found.");
        }
        return "redirect:/notifications";
    }

    /** Marks every unread notification read in one click. */
    @PostMapping("/read-all")
    @Transactional
    public String markAllRead(Principal principal, RedirectAttributes flash) {
        User user = currentUser(principal);
        List<Notification> unread = notificationRepository.findByRecipient(user).stream()
                .filter(n -> n.getStatus() != NotificationStatus.READ)
                .toList();
        Instant now = Instant.now();
        unread.forEach(n -> {
            n.setStatus(NotificationStatus.READ);
            n.setReadAt(now);
        });
        notificationRepository.saveAll(unread);
        flash.addFlashAttribute("successMessage",
                unread.isEmpty() ? "No unread notifications." : "All notifications marked as read.");
        return "redirect:/notifications";
    }

    private User currentUser(Principal principal) {
        return userRepository.findByEmail(principal.getName())
                .orElseThrow(() -> new IllegalStateException(
                        "Authenticated user not found: " + principal.getName()));
    }
}