package com.alarina.controller;

import com.alarina.controller.dto.KycSubmitRequest;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.security.UserPrincipal;
import com.alarina.service.KycService;
import jakarta.validation.Valid;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Web (Thymeleaf) controller for KYC submission and status display.
 *
 * <p>Sits in front of the existing REST {@code KycController} at
 * {@code /api/kyc/**}. Both controllers ultimately call the same
 * {@link KycService} — the REST layer serves programmatic clients
 * (mobile app, integration tests), this layer serves browser users.
 *
 * <p>State machine recap (enforced by KycService):
 * <pre>
 *   NOT_SUBMITTED ──submit()──► PENDING ──approve()──► VERIFIED
 *                                  │
 *                                  └──reject()──► REJECTED ──submit()──► PENDING
 * </pre>
 *
 * <p>Authorisation: any authenticated user (BUYER, SELLER) can manage
 * their own KYC. Admin review pages live in {@code AdminController}
 * (Section 2 Part C).
 */
@Controller
@RequestMapping("/kyc")
public class KycWebController {

    private final KycService kycService;

    public KycWebController(KycService kycService) {
        this.kycService = kycService;
    }

    /** Default KYC landing → always show status. */
    @GetMapping
    public String index() {
        return "redirect:/kyc/status";
    }

    /**
     * Render the BVN/NIN entry form. Pre-populates the form with existing
     * values for REJECTED resubmissions (BVN/NIN are AES-256 decrypted by
     * the JPA converter on read).
     *
     * <p>Redirects to status if KYC is already PENDING (under review) or
     * VERIFIED (complete) — the service would refuse the submit anyway.
     */
    @GetMapping("/submit")
    public String showSubmitForm(@AuthenticationPrincipal UserPrincipal principal,
                                 Model model) {
        User user = principal.getUser();

        if (user.getKycStatus() == KycStatus.PENDING
                || user.getKycStatus() == KycStatus.VERIFIED) {
            return "redirect:/kyc/status";
        }

        if (!model.containsAttribute("kycSubmitRequest")) {
            String existingBvn = (user.getBvn() != null) ? user.getBvn() : "";
            String existingNin = (user.getNin() != null) ? user.getNin() : "";
            model.addAttribute("kycSubmitRequest",
                    new KycSubmitRequest(existingBvn, existingNin));
        }

        model.addAttribute("user", user);
        model.addAttribute("unreadCount", 0L);
        return "kyc/submit";
    }

    /**
     * Process the BVN/NIN submission.
     *
     * <p>On validation error: re-render the form with field-level error
     * messages (no redirect, so submitted values are preserved).
     *
     * <p>On service error (e.g. illegal state transition): re-render the
     * form with the error message.
     *
     * <p>On success: redirect (PRG) to /kyc/status with a flash message.
     */
    @PostMapping("/submit")
    public String processSubmit(@AuthenticationPrincipal UserPrincipal principal,
                                @Valid @ModelAttribute("kycSubmitRequest")
                                KycSubmitRequest request,
                                BindingResult bindingResult,
                                Model model,
                                RedirectAttributes redirectAttributes) {

        if (bindingResult.hasErrors()) {
            model.addAttribute("user", principal.getUser());
            model.addAttribute("unreadCount", 0L);
            return "kyc/submit";
        }

        try {
            kycService.submit(principal.getUser(), request);
            redirectAttributes.addFlashAttribute("successMessage",
                    "KYC details submitted successfully. Awaiting admin review.");
            return "redirect:/kyc/status";
        } catch (Exception e) {
            model.addAttribute("user", principal.getUser());
            model.addAttribute("unreadCount", 0L);
            model.addAttribute("errorMessage",
                    "Submission failed: " + e.getMessage());
            return "kyc/submit";
        }
    }

    /** Show the user's current KYC state (4 possible states). */
    @GetMapping("/status")
    public String showStatus(@AuthenticationPrincipal UserPrincipal principal,
                             Model model) {
        model.addAttribute("user", principal.getUser());
        model.addAttribute("unreadCount", 0L);
        return "kyc/status";
    }
}