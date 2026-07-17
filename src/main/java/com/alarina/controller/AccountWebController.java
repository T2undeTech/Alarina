package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.User;
import com.alarina.security.UserPrincipal;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import com.alarina.service.NotificationService;
import com.alarina.service.UserService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The admin's own account management: profile (name, phone), and security
 * (password, email). Admin-only in v1. Platform-wide configuration is NOT
 * here — that would be a separate System Settings area.
 */
@Controller
@RequestMapping("/admin/account")
@PreAuthorize("hasRole('ADMIN')")
public class AccountWebController {

    private final UserService userService;
    private final NotificationService notificationService;

    public AccountWebController(UserService userService,
                                NotificationService notificationService) {
        this.userService = userService;
        this.notificationService = notificationService;
    }

    /** Profile Settings page — edit name and phone. */
    @GetMapping("/profile")
    public String profile(@AuthenticationPrincipal UserPrincipal principal, Model model) {
        addCommon(model, principal);
        return "admin/account-profile";
    }

    @PostMapping("/profile")
    public String saveProfile(@AuthenticationPrincipal UserPrincipal principal,
                              @RequestParam(required = false) String fullName,
                              @RequestParam(required = false) String phoneNumber,
                              RedirectAttributes flash) {
        try {
            userService.updateOwnProfile(principal.getUser().getId(), fullName, phoneNumber);
            flash.addFlashAttribute("successMessage", "Your profile has been updated.");
        } catch (EntityValidationException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/account/profile";
    }

    /** Account Settings page — change password and email. */
    @GetMapping("/security")
    public String security(@AuthenticationPrincipal UserPrincipal principal, Model model) {
        addCommon(model, principal);
        return "admin/account-security";
    }

    @PostMapping("/password")
    public String changePassword(@AuthenticationPrincipal UserPrincipal principal,
                                 @RequestParam(required = false) String currentPassword,
                                 @RequestParam(required = false) String newPassword,
                                 @RequestParam(required = false) String confirmPassword,
                                 RedirectAttributes flash) {
        try {
            userService.changeOwnPassword(principal.getUser().getId(),
                    currentPassword, newPassword, confirmPassword);
            flash.addFlashAttribute("successMessage", "Your password has been changed.");
        } catch (EntityValidationException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/admin/account/security";
    }

    @PostMapping("/email")
    public String changeEmail(@AuthenticationPrincipal UserPrincipal principal,
                              @RequestParam(required = false) String newEmail,
                              @RequestParam(required = false) String currentPassword,
                              HttpServletResponse response,
                              RedirectAttributes flash) {
        try {
            userService.changeOwnEmail(principal.getUser().getId(), newEmail, currentPassword);
        } catch (EntityValidationException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
            return "redirect:/admin/account/security";
        }

        // The login identity just changed. The JWT cookie still holds the OLD
        // email, so the next request would fail to load the user (the token's
        // identity no longer matches any account). Clear the cookie and send the
        // admin to log in fresh with their new email - a re-authentication event,
        // not an error. Without this, every request 500s until the token expires.
        Cookie cleared = new Cookie("alarina_jwt", "");
        cleared.setPath("/");
        cleared.setHttpOnly(true);
        cleared.setMaxAge(0);
        response.addCookie(cleared);

        return "redirect:/auth/login?emailChanged";
    }

    /** Shared model attributes the admin layout needs (name badge, unread count). */
    private void addCommon(Model model, UserPrincipal principal) {
        User me = principal.getUser();
        model.addAttribute("user", me);
        model.addAttribute("unreadCount",
                notificationService.countUnreadForRecipient(me));
    }
}