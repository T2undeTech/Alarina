package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.TransactionInvite;
import com.alarina.model.entity.User;
import com.alarina.model.enums.InviteStatus;
import com.alarina.security.UserPrincipal;
import com.alarina.service.InviteService;
import java.util.Optional;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * The public-facing side of transaction invites: the token landing page and the
 * recipient's accept / decline actions. The landing GET is reachable logged-out
 * (security permits GET /invite/*); the accept/decline POSTs require an
 * authenticated, bound recipient. The buyer's send side lives in BuyerController;
 * the recipient's inbox in SellerController.
 */
@Controller
public class InviteController {

    private final InviteService inviteService;

    public InviteController(InviteService inviteService) {
        this.inviteService = inviteService;
    }

    @GetMapping("/invite/{token}")
    public String landing(@PathVariable String token,
                          @AuthenticationPrincipal UserPrincipal principal,
                          Model model) {
        Optional<TransactionInvite> maybe = inviteService.findByTokenForLanding(token);
        if (maybe.isEmpty()) {
            return "invite/invalid";
        }
        TransactionInvite invite = maybe.get();

        // Decided invites first — an accepted/rejected/expired invite shows its
        // outcome regardless of the clock. (Checking expiry before this would
        // wrongly show "expired" for an invite that was accepted before it aged.)
        if (invite.getStatus() == InviteStatus.ACCEPTED
                || invite.getStatus() == InviteStatus.REJECTED
                || invite.getStatus() == InviteStatus.EXPIRED) {
            model.addAttribute("invite", invite);
            return "invite/already-decided";
        }

        // Still PENDING — apply read-time expiry. If it has aged past its
        // deadline, flip it to EXPIRED now and show the expired page.
        if (invite.isExpired()) {
            inviteService.markExpiredIfNeeded(invite);
            model.addAttribute("invite", invite);
            return "invite/expired";
        }

        // Live (PENDING, not expired). Fork on viewer.
        if (principal == null) {
            // Logged-out: minimal summary only (sender + item title), plus CTAs
            // carrying the token. No deal details to an unauthenticated visitor.
            model.addAttribute("senderName", invite.getSender().getFullName());
            model.addAttribute("itemTitle", invite.getItemTitle());
            model.addAttribute("token", token);
            return "invite/landing-loggedout";
        }

        User viewer = principal.getUser();

        // 2b placeholder: a logged-in viewer of an UNBOUND invite whose email or
        // phone matches the recipientIdentifier will be bound here (the same match
        // rule as signup-binding — a second call site). Not wired in 2a; 2a
        // recipients are pre-bound at send time.

        boolean isBoundRecipient = invite.getRecipient() != null
                && invite.getRecipient().getId().equals(viewer.getId());
        if (!isBoundRecipient) {
            model.addAttribute("invite", invite);
            return "invite/not-for-you";
        }

        model.addAttribute("invite", invite);
        model.addAttribute("token", token);
        return "invite/review";
    }

    @PostMapping("/invite/{token}/accept")
    public String accept(@PathVariable String token,
                         @AuthenticationPrincipal UserPrincipal principal,
                         @RequestParam(value = "dispatchConsent", required = false) Boolean dispatchConsent,
                         RedirectAttributes flash) {
        User accepter = principal.getUser();
        try {
            Transaction tx = inviteService.acceptInvite(
                    token, accepter, Boolean.TRUE.equals(dispatchConsent));
            flash.addFlashAttribute("successMessage",
                    "Invite accepted. The transaction is now active — review it and proceed "
                            + "when you're ready.");
            return "redirect:/seller/transactions/" + tx.getId();
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
            return "redirect:/invite/" + token;
        }
    }

    @PostMapping("/invite/{token}/decline")
    public String decline(@PathVariable String token,
                          @AuthenticationPrincipal UserPrincipal principal,
                          @RequestParam(value = "reason", required = false) String reason,
                          RedirectAttributes flash) {
        User recipient = principal.getUser();
        try {
            inviteService.declineInvite(token, recipient, reason);
            flash.addFlashAttribute("successMessage",
                    "Invite declined. The sender has been notified.");
            return "redirect:/seller/invites";
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
            return "redirect:/invite/" + token;
        }
    }
}