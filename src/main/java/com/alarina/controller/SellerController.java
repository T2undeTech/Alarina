package com.alarina.controller;

import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.security.UserPrincipal;
import com.alarina.service.TransactionService;
import java.util.Comparator;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import com.alarina.exception.EntityValidationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import com.alarina.exception.InvalidStateException;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Browser-facing seller console. Lands sellers on their dashboard with a
 * KYC banner (when unverified), a prominent action strip when buyer
 * requests are awaiting acceptance, and a list of every transaction
 * where they participate.
 *
 * Authorization is enforced at two layers:
 *   - URL: WebSecurityConfig maps /seller/** to hasRole('SELLER').
 *   - Controller: this class is annotated @PreAuthorize("hasRole('SELLER')").
 *
 * Unlike the buyer dashboard there is no "New Transaction" CTA — sellers
 * never initiate transactions; they accept, reject, dispatch, and deliver
 * what buyers send their way.
 */
@Controller
@RequestMapping("/seller")
@PreAuthorize("hasRole('SELLER')")
public class SellerController {

    private final TransactionService transactionService;

    public SellerController(TransactionService transactionService) {
        this.transactionService = transactionService;
    }

    /** Bare /seller → canonical dashboard URL. */
    @GetMapping
    public String sellerRoot() {
        return "redirect:/seller/dashboard";
    }

    @GetMapping("/dashboard")
    public String dashboard(@AuthenticationPrincipal UserPrincipal principal,
                            Model model) {
        User seller = principal.getUser();

        // Most recent first — sort in the controller since the repository
        // method (findByBuyerOrSeller) doesn't impose ordering.
        List<Transaction> transactions = transactionService.findForUser(seller).stream()
                .sorted(Comparator.comparing(Transaction::getCreatedAt).reversed())
                .toList();

        // Surface buyer-initiated transactions awaiting the seller's response.
        // INITIATED is the seller's primary action state — accept or reject.
        long pendingAcceptanceCount = transactions.stream()
                .filter(t -> t.getStatus() == TransactionStatus.INITIATED)
                .count();
        long activeCount = transactions.stream()
                .filter(t -> isActive(t.getStatus()))
                .count();
        long completedCount = transactions.stream()
                .filter(t -> t.getStatus() == TransactionStatus.COMPLETED)
                .count();

        model.addAttribute("user", seller);
        model.addAttribute("transactions", transactions);
        model.addAttribute("totalCount", transactions.size());
        model.addAttribute("pendingAcceptanceCount", pendingAcceptanceCount);
        model.addAttribute("activeCount", activeCount);
        model.addAttribute("completedCount", completedCount);
        return "seller/dashboard";
    }

    /**
     * Read-only transaction detail, seller side. Same viewer-scoped lookup
     * and same non-leaky fallback as the buyer console.
     */
    @GetMapping("/transactions/{id}")
    public String transactionDetail(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    RedirectAttributes flash,
                                    Model model) {
        User seller = principal.getUser();
        try {
            Transaction tx = transactionService.findById(id, seller);
            model.addAttribute("user", seller);
            model.addAttribute("tx", tx);
            return "seller/transaction-detail";
        } catch (EntityValidationException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", "That transaction could not be found.");
            return "redirect:/seller/dashboard";
        }
    }

    /**
     * Seller accepts a pending request, moving it to ACCEPTED and stamping
     * acceptedAt (and recording seller fee-agreement consent, inside the
     * service). Service enforces seller-only + INITIATED-only.
     */
    @PostMapping("/transactions/{id}/accept")
    public String acceptTransaction(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            transactionService.acceptTransaction(id, seller);
            flash.addFlashAttribute("successMessage",
                    "Transaction #" + id + " accepted. The buyer can now fund the escrow.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller rejects a pending request. The optional reason is passed
     * through to the buyer's notification (it is not persisted on the
     * transaction). Service enforces seller-only + INITIATED-only.
     */
    @PostMapping("/transactions/{id}/reject")
    public String rejectTransaction(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    @RequestParam(value = "reason", required = false) String reason,
                                    RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            transactionService.rejectTransaction(id, seller, reason);
            flash.addFlashAttribute("successMessage", "Transaction #" + id + " has been rejected.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller records consent to Local Dispatch for this transaction.
     */
    @PostMapping("/transactions/{id}/consent")
    public String consentLocalDispatch(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            transactionService.recordSellerDispatchConsent(id, seller);
            flash.addFlashAttribute("successMessage",
                    "Your consent to Local Dispatch has been recorded.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * "Active" = anything not in a terminal state. Mirrors the buyer-side
     * definition so the two dashboards report counts on the same basis.
     */
    private static boolean isActive(TransactionStatus s) {
        return s != TransactionStatus.COMPLETED
                && s != TransactionStatus.CANCELLED
                && s != TransactionStatus.REJECTED
                && s != TransactionStatus.REFUNDED;
    }
}