package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.ReferralLink;
import com.alarina.model.entity.User;
import com.alarina.security.UserPrincipal;
import com.alarina.service.InviteService;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * "Refer a friend" — where any signed-in user generates a link that brings a
 * NEW person to Alarina (crediting the referrer when they sign up). Distinct
 * from a transaction invite: a referral carries no deal and creates no
 * transaction; it is purely "come join the platform".
 *
 * Deliberately NOT role-gated and NOT KYC-gated: referring someone to join is
 * open to every authenticated user (buyer, seller, admin) regardless of KYC
 * state — you don't need to be able to transact to invite a friend. Access is
 * the WebSecurityConfig anyRequest().authenticated() default; no @PreAuthorize.
 */
@Controller
@RequestMapping("/referrals")
public class ReferralController {

    private final InviteService inviteService;

    public ReferralController(InviteService inviteService) {
        this.inviteService = inviteService;
    }

    /**
     * The Refer-a-friend page: the generate form and the user's existing
     * referral links (newest first) with their shareable URLs and status.
     */
    @GetMapping
    public String referrals(@AuthenticationPrincipal UserPrincipal principal,
                            Model model) {
        User user = principal.getUser();
        List<ReferralLink> referrals = inviteService.listReferralsBy(user);

        // token -> full shareable URL, mirroring the sent-invites map pattern
        // (built here so the template links each row without string-building).
        Map<Long, String> referralUrls = new HashMap<>();
        for (ReferralLink r : referrals) {
            if (r.getToken() != null) {
                referralUrls.put(r.getId(), inviteService.referralUrl(r.getToken()));
            }
        }

        model.addAttribute("user", user);
        model.addAttribute("referrals", referrals);
        model.addAttribute("referralUrls", referralUrls);
        return "referral/referrals";
    }

    /**
     * Generate a new referral link (optional note), then return to the page
     * with the new link shown. The backend enforces uniqueness and expiry.
     */
    @PostMapping("/generate")
    public String generate(@AuthenticationPrincipal UserPrincipal principal,
                           @RequestParam(value = "note", required = false) String note,
                           RedirectAttributes flash) {
        User user = principal.getUser();
        inviteService.generateReferralLink(user, note);
        flash.addFlashAttribute("successMessage",
                "Referral link created. Share it with someone you'd like to invite to "
                        + "Alarina — you'll be notified when they sign up.");
        return "redirect:/referrals";
    }

    /**
     * Hide a settled referral from the list (soft delete). The service enforces
     * ownership and the settled-state rule; a guard failure surfaces as a flash.
     */
    @PostMapping("/{id}/hide")
    public String hide(@AuthenticationPrincipal UserPrincipal principal,
                       @org.springframework.web.bind.annotation.PathVariable Long id,
                       RedirectAttributes flash) {
        try {
            inviteService.hideReferral(id, principal.getUser());
            flash.addFlashAttribute("successMessage", "Referral hidden from your list.");
        } catch (EntityValidationException | InvalidStateException
                 | org.springframework.security.access.AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/referrals";
    }
}