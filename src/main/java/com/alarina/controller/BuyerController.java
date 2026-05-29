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

/**
 * Browser-facing buyer console. Lands buyers on their dashboard with a
 * KYC banner (when unverified), a KYC-gated "New Transaction" CTA, and a
 * list of all transactions where they participate.
 *
 * Authorization is enforced at two layers:
 *   - URL: WebSecurityConfig maps /buyer/** to hasRole('BUYER').
 *   - Controller: this class is annotated @PreAuthorize("hasRole('BUYER')").
 *
 * Layout-contract model attributes (`user`, `currentPath`, `unreadCount`)
 * are supplied here and in GlobalModelAttributes, so the navbar and
 * kyc-banner fragments render correctly without per-handler boilerplate.
 */
@Controller
@RequestMapping("/buyer")
@PreAuthorize("hasRole('BUYER')")
public class BuyerController {

    private final TransactionService transactionService;

    public BuyerController(TransactionService transactionService) {
        this.transactionService = transactionService;
    }

    /** Bare /buyer → canonical dashboard URL. */
    @GetMapping
    public String buyerRoot() {
        return "redirect:/buyer/dashboard";
    }

    @GetMapping("/dashboard")
    public String dashboard(@AuthenticationPrincipal UserPrincipal principal,
                            Model model) {
        User buyer = principal.getUser();

        // Most recent first — sort in the controller since the repository
        // method (findByBuyerOrSeller) doesn't impose ordering.
        List<Transaction> transactions = transactionService.findForUser(buyer).stream()
                .sorted(Comparator.comparing(Transaction::getCreatedAt).reversed())
                .toList();

        long activeCount = transactions.stream()
                .filter(t -> isActive(t.getStatus()))
                .count();
        long completedCount = transactions.stream()
                .filter(t -> t.getStatus() == TransactionStatus.COMPLETED)
                .count();

        model.addAttribute("user", buyer);
        model.addAttribute("transactions", transactions);
        model.addAttribute("totalCount", transactions.size());
        model.addAttribute("activeCount", activeCount);
        model.addAttribute("completedCount", completedCount);
        return "buyer/dashboard";
    }

    /**
     * "Active" = anything not in a terminal state. Used for the in-flight
     * count tile on the dashboard so the buyer sees what still needs
     * attention versus what's already settled.
     */
    private static boolean isActive(TransactionStatus s) {
        return s != TransactionStatus.COMPLETED
                && s != TransactionStatus.CANCELLED
                && s != TransactionStatus.REJECTED
                && s != TransactionStatus.REFUNDED;
    }
}