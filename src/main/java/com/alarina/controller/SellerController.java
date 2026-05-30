package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.security.UserPrincipal;
import com.alarina.service.TransactionFeeService;
import com.alarina.service.TransactionService;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import org.springframework.security.access.AccessDeniedException;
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
 * Browser-facing seller console: dashboard, the read-only detail page,
 * and the seller-side lifecycle actions (accept / reject a pending
 * request). Dispatch lives in the escrow engine and is surfaced in S3.5.
 *
 * Authorization: WebSecurityConfig maps /seller/** to hasRole('SELLER'),
 * and this class is @PreAuthorize-gated.
 */
@Controller
@RequestMapping("/seller")
@PreAuthorize("hasRole('SELLER')")
public class SellerController {

    private final TransactionService transactionService;
    private final TransactionFeeService feeService;

    public SellerController(TransactionService transactionService,
                            TransactionFeeService feeService) {
        this.transactionService = transactionService;
        this.feeService = feeService;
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

        List<Transaction> transactions = transactionService.findForUser(seller).stream()
                .sorted(Comparator.comparing(Transaction::getCreatedAt).reversed())
                .toList();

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

    @GetMapping("/transactions/{id}")
    public String transactionDetail(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    RedirectAttributes flash,
                                    Model model) {
        User seller = principal.getUser();
        try {
            Transaction tx = transactionService.findById(id, seller);
            BigDecimal sellerFee = feeService.calculateSellerFee(tx.getAgreedAmount());
            model.addAttribute("user", seller);
            model.addAttribute("tx", tx);
            model.addAttribute("sellerFee", sellerFee);
            model.addAttribute("sellerNet", tx.getAgreedAmount().subtract(sellerFee));
            return "seller/transaction-detail";
        } catch (EntityValidationException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", "That transaction could not be found.");
            return "redirect:/seller/dashboard";
        }
    }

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

    private static boolean isActive(TransactionStatus s) {
        return s != TransactionStatus.COMPLETED
                && s != TransactionStatus.CANCELLED
                && s != TransactionStatus.REJECTED
                && s != TransactionStatus.REFUNDED;
    }
}