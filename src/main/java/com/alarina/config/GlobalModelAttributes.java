package com.alarina.config;

import com.alarina.security.UserPrincipal;
import com.alarina.service.NotificationService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

/**
 * Exposes per-request model attributes to every Thymeleaf view served by
 * controllers under com.alarina.controller. Two attributes are provided:
 *
 *   currentPath  — the request URI, used by the navbar fragment for
 *                  active-link highlighting. Thymeleaf 3.1 removed the
 *                  #request expression utility, so this advice fills that gap.
 *
 *   unreadCount  — count of the current user's notifications whose status is
 *                  not READ. Drives the navbar bell badge across every
 *                  authenticated page. Centralising this here removes the
 *                  per-controller 0L placeholder that previously caused the
 *                  badge to misreport zero on KYC and admin pages while
 *                  reporting correctly on the notifications page.
 *
 * For anonymous requests (login/register pages, where @AuthenticationPrincipal
 * resolves to null because the principal isn't a UserPrincipal), unreadCount
 * returns 0L — the navbar only renders for authenticated users anyway, so
 * this is the safe default.
 *
 * Scoped to com.alarina.controller so it applies to both @Controller and
 * @RestController beans, but not Spring's framework controllers. The model
 * attributes are harmless on REST API responses (the JSON serialiser doesn't
 * consume them); the per-request count query is a single indexed lookup.
 */
@ControllerAdvice(basePackages = "com.alarina.controller")
public class GlobalModelAttributes {

    private final NotificationService notificationService;

    public GlobalModelAttributes(NotificationService notificationService) {
        this.notificationService = notificationService;
    }

    @ModelAttribute("currentPath")
    public String currentPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        return uri != null ? uri : "";
    }

    @ModelAttribute("unreadCount")
    public long unreadCount(@AuthenticationPrincipal UserPrincipal principal) {
        if (principal == null) {
            // Anonymous request — no recipient to count for.
            return 0L;
        }
        return notificationService.countUnreadForRecipient(principal.getUser());
    }
}