package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.User;
import com.alarina.security.UserPrincipal;
import com.alarina.service.NotificationService;
import com.alarina.service.UserService;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
 * A signed-in user's own account settings: their profile (name, phone) and
 * their security details (password, email). Open to any authenticated user
 * because the settings are the same whoever you are - the account being
 * edited is always the one you are signed in as.
 *
 * <p>The user is taken from the security principal, never from the request,
 * so there is no way to edit someone else's account by changing a parameter.
 *
 * <p>Every role uses these pages, including admins - the page picks whichever
 * shell suits the viewer, so there is one implementation rather than one per
 * role.
 */
@Controller
@RequestMapping("/account")
@PreAuthorize("isAuthenticated()")
public class AccountController {

    private final UserService userService;
    private final NotificationService notificationService;

    public AccountController(UserService userService,
                             NotificationService notificationService) {
        this.userService = userService;
        this.notificationService = notificationService;
    }

    @GetMapping("/profile")
    public String profile(@AuthenticationPrincipal UserPrincipal principal, Model model) {
        addCommon(model, principal);
        return "account/profile";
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
        return "redirect:/account/profile";
    }

    @GetMapping("/security")
    public String security(@AuthenticationPrincipal UserPrincipal principal, Model model) {
        addCommon(model, principal);
        return "account/security";
    }

    @PostMapping("/password")
    public String changePassword(@AuthenticationPrincipal UserPrincipal principal,
                                 @RequestParam(required = false) String currentPassword,
                                 @RequestParam(required = false) String newPassword,
                                 @RequestParam(required = false) String confirmPassword,
                                 HttpServletRequest request,
                                 RedirectAttributes flash) {
        try {
            userService.changeOwnPassword(principal.getUser().getId(),
                    currentPassword, newPassword, confirmPassword,
                    request.getRemoteAddr());
            // The password change bumped the user's token version, so this
            // session's cookie is now revoked. Send them straight to login
            // with a message - redirecting back to /account/security would
            // just bounce off the revoked session with an unrendered flash.
            return "redirect:/auth/login?passwordChanged";
        } catch (EntityValidationException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/account/security";
    }

    @PostMapping("/email")
    public String changeEmail(@AuthenticationPrincipal UserPrincipal principal,
                              @RequestParam(required = false) String newEmail,
                              @RequestParam(required = false) String currentPassword,
                              HttpServletRequest request,
                              HttpServletResponse response,
                              RedirectAttributes flash) {
        try {
            userService.changeOwnEmail(principal.getUser().getId(), newEmail, currentPassword,
                    request.getRemoteAddr());
        } catch (EntityValidationException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
            return "redirect:/account/security";
        }

        // The login identity just changed. The session token still holds the
        // old email, so the next request would fail to load the user. Clear it
        // and send them to sign in fresh - a re-authentication, not an error.
        Cookie cleared = new Cookie("alarina_jwt", "");
        cleared.setPath("/");
        cleared.setHttpOnly(true);
        cleared.setMaxAge(0);
        response.addCookie(cleared);

        return "redirect:/auth/login?emailChanged";
    }


    /** Model attributes the shared layout needs on every settings page. */
    private void addCommon(Model model, UserPrincipal principal) {
        User me = principal.getUser();
        model.addAttribute("user", me);
        model.addAttribute("unreadCount",
                notificationService.countUnreadForRecipient(me));
    }
}