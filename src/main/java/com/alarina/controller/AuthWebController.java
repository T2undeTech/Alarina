package com.alarina.controller;

import com.alarina.controller.dto.RegisterRequest;
import com.alarina.model.entity.User;
import com.alarina.service.InviteService;
import com.alarina.service.UserService;
import jakarta.validation.Valid;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Browser-facing auth pages.
 *
 *  GET  /auth/login    → renders templates/auth/login.html
 *                        (POST /auth/login is handled by Spring Security formLogin
 *                         — no method here for that.)
 *  GET  /auth/register → renders templates/auth/register.html
 *  POST /auth/register → processes the form-encoded registration, optionally
 *                        consumes an invite token, redirects to /auth/login
 *                        with a flash message.
 *  POST /auth/logout   → handled by Spring Security logout configuration.
 */
@Controller
@RequestMapping("/auth")
public class AuthWebController {

    private final UserService userService;
    private final InviteService inviteService;

    public AuthWebController(UserService userService, InviteService inviteService) {
        this.userService   = userService;
        this.inviteService = inviteService;
    }

    @GetMapping("/login")
    public String showLoginForm() {
        return "auth/login";
    }

    /**
     * The suspension notice page — the only page a suspended user can reach
     * (ModerationEnforcementFilter redirects all their other requests here).
     * Shows why and until when, in WAT, plus a sign-out button.
     */
    @GetMapping("/suspended")
    public String suspended(
            @org.springframework.security.core.annotation.AuthenticationPrincipal
            com.alarina.security.UserPrincipal principal,
            org.springframework.ui.Model model) {
        if (principal == null) {
            return "redirect:/auth/login";
        }
        com.alarina.model.entity.User me = userService.findById(principal.getUser().getId());
        if (me.getSuspendedUntil() == null
                || !me.getSuspendedUntil().isAfter(java.time.Instant.now())) {
            // Not (or no longer) suspended — nothing to see here.
            return "redirect:/";
        }
        model.addAttribute("suspendedUntil",
                java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy, HH:mm")
                        .withZone(java.time.ZoneId.of("Africa/Lagos"))
                        .format(me.getSuspendedUntil()));
        model.addAttribute("suspensionReason", me.getSuspensionReason());
        return "auth/suspended";
    }

    @GetMapping("/register")
    public String showRegisterForm(
            @RequestParam(value = "invite", required = false) String inviteToken,
            org.springframework.ui.Model model) {
        // If arriving via a transaction-invite link that's still live, the
        // account will be a seller (accepting the invite makes them the seller),
        // so default the form's role to SELLER and lock the choice. A stale or
        // bogus token falls through to the normal buyer default.
        boolean invited = inviteService.isBindableInvite(inviteToken);
        if (!model.containsAttribute("registerRequest")) {
            com.alarina.model.enums.UserRole defaultRole = invited
                    ? com.alarina.model.enums.UserRole.SELLER
                    : com.alarina.model.enums.UserRole.BUYER;
            model.addAttribute("registerRequest",
                    new RegisterRequest(null, null, null, null, defaultRole));
        }
        model.addAttribute("invitedSeller", invited);
        return "auth/register";
    }

    @PostMapping("/register")
    public String processRegister(
            @Valid @ModelAttribute RegisterRequest request,
            BindingResult binding,
            @RequestParam(value = "token", required = false) String referralToken,
            @RequestParam(value = "invite", required = false) String inviteToken,
            RedirectAttributes ra,
            org.springframework.ui.Model model) {

        if (binding.hasErrors()) {
            // Return the view (not a redirect) so the BindingResult survives
            // and th:errors can render per-field. Typed values are preserved
            // because the bound registerRequest is already in the model.
            model.addAttribute("invitedSeller", inviteService.isBindableInvite(inviteToken));
            return "auth/register";
        }

        try {
            // Transaction-invite signup: if the ?invite= token resolves to a live
            // invite, the account must be a SELLER (accepting the invite makes them
            // the seller). Records are immutable, so rebuild the request with the
            // seller role before registering — the form's role choice is overridden
            // only for a genuinely live invite; a stale/bogus token leaves it alone.
            RegisterRequest toRegister = request;
            boolean invited = inviteService.isBindableInvite(inviteToken);
            if (invited) {
                toRegister = new RegisterRequest(
                        request.email(),
                        request.password(),
                        request.fullName(),
                        request.phoneNumber(),
                        com.alarina.model.enums.UserRole.SELLER);
            }

            User newUser = userService.register(toRegister);

            // Referral link (?token=): consume it to credit the referrer. Never throws.
            if (referralToken != null && !referralToken.isBlank()) {
                inviteService.processExternalInviteOnSignup(referralToken, newUser);
            }

            // Transaction invite (?invite=): bind this account to the invite if it
            // is the intended recipient (identifier match, checked in the service).
            // Never throws — a bind failure must not break registration.
            if (inviteToken != null && !inviteToken.isBlank()) {
                inviteService.bindTransactionInviteOnSignup(inviteToken, newUser);
            }

            ra.addFlashAttribute("successMessage", invited
                    ? "Account created. Please sign in — your invitation is waiting on your "
                    + "Invitations page."
                    : "Account created. Please sign in.");
            return "redirect:/auth/login";

        } catch (Exception e) {
            // Business failure (e.g. email already registered) is not a field
            // error - surface it at the top of the form, still returning the
            // view so the user's typed values are preserved. errorMessage is
            // read by the same template block that flash used.
            model.addAttribute("invitedSeller", inviteService.isBindableInvite(inviteToken));
            model.addAttribute("errorMessage", e.getMessage());
            return "auth/register";
        }
    }
}