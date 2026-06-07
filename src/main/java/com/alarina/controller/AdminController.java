package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.User;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.FaultType;
import com.alarina.model.enums.KycStatus;
import com.alarina.security.UserPrincipal;
import com.alarina.service.DisputeService;
import com.alarina.service.KycService;
import java.math.BigDecimal;
import java.util.List;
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
 * Routes align with the navbar fragment in common/layout.html:
 *   GET  /admin            → redirect to /admin/dashboard (canonical)
 *   GET  /admin/dashboard  → dashboard
 *   GET  /admin/kyc/queue  → KYC review queue
 *   GET  /admin/kyc/{id}   → single-submission review
 *   POST /admin/kyc/{id}/approve, /reject → state transitions (PRG)
 *
 * /admin/kyc/queue (literal) and /admin/kyc/{id} (capture) coexist safely
 * under Spring's PathPatternParser, which prefers the more specific literal.
 *
 * Authorization enforced at three layers: URL (WebSecurityConfig /admin/**),
 * controller (@PreAuthorize here), and service (KycService @PreAuthorize).
 * Every rendering handler feeds the layout contract: `user` + `unreadCount`.
 */
@Controller
@RequestMapping("/admin")
@PreAuthorize("hasRole('ADMIN')")
public class AdminController {

    private final KycService kycService;
    private final DisputeService disputeService;

    public AdminController(KycService kycService, DisputeService disputeService) {
        this.kycService = kycService;
        this.disputeService = disputeService;
    }

    /** Bare /admin → canonical dashboard URL. */
    @GetMapping
    public String adminRoot() {
        return "redirect:/admin/dashboard";
    }

    @GetMapping("/dashboard")
    public String dashboard(@AuthenticationPrincipal UserPrincipal principal,
                            Model model) {
        model.addAttribute("user", principal.getUser());
        model.addAttribute("pendingKycCount", kycService.getPending().size());
        return "admin/dashboard";
    }

    @GetMapping("/kyc/queue")
    public String kycQueue(@AuthenticationPrincipal UserPrincipal principal,
                           Model model) {
        model.addAttribute("user", principal.getUser());
        model.addAttribute("pendingUsers", kycService.getPending());
        return "admin/kyc-queue";
    }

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
            return "redirect:/admin/kyc/queue";
        }

        model.addAttribute("user", principal.getUser());
        model.addAttribute("kycUser", reviewed);
        return "admin/kyc-review";
    }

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
        return "redirect:/admin/kyc/queue";
    }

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
        return "redirect:/admin/kyc/queue";
    }

    // ── Dispute queue ────────────────────────────────────────────────────

    @GetMapping("/disputes")
    public String disputeQueue(@AuthenticationPrincipal UserPrincipal principal,
                               Model model) {
        List<Dispute> all = disputeService.listAllForAdmin();
        List<Dispute> active = all.stream()
                .filter(d -> d.getStatus() == DisputeStatus.OPEN
                        || d.getStatus() == DisputeStatus.UNDER_REVIEW)
                .toList();
        List<Dispute> settled = all.stream()
                .filter(d -> d.getStatus() == DisputeStatus.RESOLVED
                        || d.getStatus() == DisputeStatus.CLOSED)
                .toList();
        model.addAttribute("user", principal.getUser());
        model.addAttribute("activeDisputes", active);
        model.addAttribute("settledDisputes", settled);
        return "admin/disputes";
    }

    @GetMapping("/disputes/{id}")
    public String disputeDetail(@PathVariable Long id,
                                @AuthenticationPrincipal UserPrincipal principal,
                                Model model,
                                RedirectAttributes redirectAttributes) {
        try {
            model.addAttribute("user", principal.getUser());
            model.addAttribute("dispute",
                    disputeService.fetchForViewer(id, principal.getUser()));
            return "admin/dispute-detail";
        } catch (EntityValidationException ex) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "That dispute could not be found.");
            return "redirect:/admin/disputes";
        }
    }

    @PostMapping("/disputes/{id}/review")
    public String startReview(@PathVariable Long id,
                              @AuthenticationPrincipal UserPrincipal principal,
                              RedirectAttributes redirectAttributes) {
        try {
            disputeService.startReview(id, principal.getUser());
            redirectAttributes.addFlashAttribute("successMessage",
                    "Dispute #" + id + " is now under review.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    @PostMapping("/disputes/{id}/resolve")
    public String resolveDispute(@PathVariable Long id,
                                 @AuthenticationPrincipal UserPrincipal principal,
                                 @RequestParam DisputeOutcome outcome,
                                 @RequestParam(required = false) FaultType faultType,
                                 @RequestParam(required = false) BigDecimal partialRefundAmount,
                                 @RequestParam(required = false) String buyerNote,
                                 @RequestParam(required = false) String sellerNote,
                                 RedirectAttributes redirectAttributes) {
        try {
            disputeService.resolve(id, principal.getUser(), outcome, buyerNote, sellerNote,
                    partialRefundAmount, faultType);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Dispute #" + id + " resolved (" + outcome.name() + ").");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    @PostMapping("/disputes/{id}/close")
    public String closeDispute(@PathVariable Long id,
                               @AuthenticationPrincipal UserPrincipal principal,
                               RedirectAttributes redirectAttributes) {
        try {
            disputeService.close(id, principal.getUser());
            redirectAttributes.addFlashAttribute("successMessage",
                    "Dispute #" + id + " has been closed.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }
}