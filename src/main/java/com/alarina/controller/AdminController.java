package com.alarina.controller;

import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.security.UserPrincipal;
import com.alarina.service.KycService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Browser-facing admin console.
 *
 * Authorization is enforced at THREE layers (defence in depth):
 *   1. URL      — WebSecurityConfig maps /admin/** → hasRole('ADMIN').
 *   2. Controller — this class is annotated @PreAuthorize("hasRole('ADMIN')").
 *   3. Service  — KycService.getPending/getForReview/approve/reject each
 *                 carry @PreAuthorize("hasRole('ADMIN')").
 *
 * Every rendering handler feeds the shared layout contract: `user` (consumed
 * by the navbar/kyc-banner fragments) and `unreadCount` (notification badge),
 * matching KycWebController. State-changing operations use Post/Redirect/Get.
 */
@Controller
@RequestMapping("/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {

    private final KycService kycService;

    public AdminController(KycService kycService) {
        this.kycService = kycService;
    }

    /**
     * Admin landing page. Surfaces the count of KYC submissions awaiting
     * review. Richer platform statistics arrive in Section 5.
     */
    @GetMapping
    public String dashboard(@AuthenticationPrincipal UserPrincipal principal,
                            Model model) {
        model.addAttribute("user", principal.getUser());
        model.addAttribute("unreadCount", 0L);
        model.addAttribute("pendingKycCount", kycService.getPending().size());
        return "admin/dashboard";
    }

    /**
     * KYC review queue — every user currently in PENDING state.
     */
    @GetMapping("/kyc")
    public String kycQueue(@AuthenticationPrincipal UserPrincipal principal,
                           Model model) {
        model.addAttribute("user", principal.getUser());
        model.addAttribute("unreadCount", 0L);
        model.addAttribute("pendingUsers", kycService.getPending());
        return "admin/kyc-queue";
    }

    /**
     * Single-submission review screen. Displays the decrypted BVN and NIN so
     * the admin can verify identity — the only screen rendering these in
     * plaintext, and ADMIN-restricted. The reviewed user is exposed as
     * `kycUser` to avoid colliding with `user` (the logged-in admin, which the
     * layout fragments consume).
     *
     * If the submission is no longer PENDING, redirect back to the queue with
     * an informational message rather than showing controls that would fail
     * at the service layer.
     */
    @GetMapping("/kyc/{userId}")
    public String kycReview(@PathVariable Long userId,
                            @AuthenticationPrincipal UserPrincipal principal,
                            Model model,
                            RedirectAttributes redirectAttributes) {
        User reviewed = kycService.getForReview(userId);

        if (reviewed.getKycStatus() != KycStatus.PENDING) {
            redirectAttributes.addFlashAttribute("infoMessage",
                    reviewed.getFullName() + "'s submission is no longer pending review "
                            + "(current status: " + reviewed.getKycStatus() + ").");
            return "redirect:/admin/kyc";
        }

        model.addAttribute("user", principal.getUser());
        model.addAttribute("unreadCount", 0L);
        model.addAttribute("kycUser", reviewed);
        return "admin/kyc-review";
    }

    /**
     * Approve a pending KYC submission. PRG → queue with flash result.
     */
    @PostMapping("/kyc/{userId}/approve")
    public String approve(@PathVariable Long userId,
                          RedirectAttributes redirectAttributes) {
        try {
            User approved = kycService.approve(userId);
            redirectAttributes.addFlashAttribute("successMessage",
                    approved.getFullName() + "'s KYC has been approved and verified.");
        } catch (InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/kyc";
    }

    /**
     * Reject a pending KYC submission with an optional reason. The service
     * retains BVN/NIN so the user can correct and resubmit. PRG → queue.
     */
    @PostMapping("/kyc/{userId}/reject")
    public String reject(@PathVariable Long userId,
                         @RequestParam(required = false) String reason,
                         RedirectAttributes redirectAttributes) {
        try {
            User rejected = kycService.reject(userId, reason);
            redirectAttributes.addFlashAttribute("successMessage",
                    rejected.getFullName() + "'s KYC has been rejected. They have been notified.");
        } catch (InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/kyc";
    }
}