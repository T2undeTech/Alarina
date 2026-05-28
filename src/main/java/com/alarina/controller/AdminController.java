package com.alarina.controller;

import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.service.KycService;
import org.springframework.security.access.prepost.PreAuthorize;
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
 * All state-changing operations follow the Post/Redirect/Get pattern,
 * redirecting to the queue with a flash result so a refresh never replays
 * an approve/reject.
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
     * review so the admin sees queue depth at a glance. Richer platform
     * statistics (transactions, disputes, revenue) arrive in Section 5.
     */
    @GetMapping
    public String dashboard(Model model) {
        model.addAttribute("pendingKycCount", kycService.getPending().size());
        return "admin/dashboard";
    }

    /**
     * KYC review queue — every user currently in PENDING state.
     */
    @GetMapping("/kyc")
    public String kycQueue(Model model) {
        model.addAttribute("pendingUsers", kycService.getPending());
        return "admin/kyc-queue";
    }

    /**
     * Single-submission review screen. Displays the decrypted BVN and NIN so
     * the admin can verify identity — the only screen rendering these in
     * plaintext, and ADMIN-restricted.
     *
     * If the submission is no longer PENDING (another admin actioned it, or a
     * stale link), redirect back to the queue with an informational message
     * rather than showing approve/reject controls that would fail at the
     * service layer.
     */
    @GetMapping("/kyc/{userId}")
    public String kycReview(@PathVariable Long userId,
                            Model model,
                            RedirectAttributes redirectAttributes) {
        User user = kycService.getForReview(userId);

        if (user.getKycStatus() != KycStatus.PENDING) {
            redirectAttributes.addFlashAttribute("infoMessage",
                    user.getFullName() + "'s submission is no longer pending review "
                            + "(current status: " + user.getKycStatus() + ").");
            return "redirect:/admin/kyc";
        }

        model.addAttribute("kycUser", user);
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