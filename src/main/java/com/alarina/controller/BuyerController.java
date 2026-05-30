package com.alarina.controller;

import com.alarina.controller.dto.CreateTransactionRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.model.enums.UserRole;
import com.alarina.repository.UserRepository;
import com.alarina.security.UserPrincipal;
import com.alarina.service.TransactionService;
import jakarta.validation.Valid;
import java.util.Comparator;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.PathVariable;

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
    private final UserRepository userRepository;

    public BuyerController(TransactionService transactionService,
                           UserRepository userRepository) {
        this.transactionService = transactionService;
        this.userRepository = userRepository;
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
     * Render the new-transaction form. KYC-gated: unverified buyers
     * cannot reach the form. The dashboard CTA is already disabled for
     * them, but a direct URL hit lands here too — defence in depth.
     */
    @GetMapping("/transactions/create")
    public String newTransactionForm(@AuthenticationPrincipal UserPrincipal principal,
                                     RedirectAttributes flash,
                                     Model model) {
        User buyer = principal.getUser();

        if (buyer.getKycStatus() != KycStatus.VERIFIED) {
            flash.addFlashAttribute("errorMessage",
                    "You must complete KYC verification before creating a transaction.");
            return "redirect:/buyer/dashboard";
        }

        model.addAttribute("user", buyer);
        model.addAttribute("request", emptyRequest());
        model.addAttribute("sellers", verifiedSellers());
        return "buyer/transaction-new";
    }

    /**
     * Handle form submission. Bean Validation catches DTO-level errors
     * (required fields, future deadline, size limits); the service then
     * re-checks domain rules (amount range, KYC of seller, no
     * self-trade). On any validation failure the form is re-rendered
     * with the submitted values preserved; on success the buyer lands
     * back on the dashboard with a success flash.
     */
    @PostMapping("/transactions/create")
    public String createTransaction(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @ModelAttribute("request") CreateTransactionRequest request,
            BindingResult bindingResult,
            RedirectAttributes flash,
            Model model) {

        User buyer = principal.getUser();

        if (buyer.getKycStatus() != KycStatus.VERIFIED) {
            flash.addFlashAttribute("errorMessage",
                    "You must complete KYC verification before creating a transaction.");
            return "redirect:/buyer/dashboard";
        }

        if (bindingResult.hasErrors()) {
            model.addAttribute("user", buyer);
            model.addAttribute("sellers", verifiedSellers());
            return "buyer/transaction-new";
        }

        try {
            Transaction created = transactionService.createTransaction(buyer, request);
            flash.addFlashAttribute("successMessage",
                    "Transaction #" + created.getId() + " created and sent to "
                            + created.getSeller().getFullName() + " for acceptance.");
            return "redirect:/buyer/dashboard";
        } catch (EntityValidationException | InvalidStateException e) {
            model.addAttribute("user", buyer);
            model.addAttribute("sellers", verifiedSellers());
            model.addAttribute("errorMessage", e.getMessage());
            return "buyer/transaction-new";
        }
    }


    /**
     * Read-only transaction detail. Uses the viewer-scoped service lookup,
     * so a buyer can only open transactions they participate in; any other
     * id — non-existent or belonging to someone else — is funnelled to the
     * same generic "not found" redirect so the page never reveals whether a
     * given transaction exists.
     */
    @GetMapping("/transactions/{id}")
    public String transactionDetail(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    RedirectAttributes flash,
                                    Model model) {
        User buyer = principal.getUser();
        try {
            Transaction tx = transactionService.findById(id, buyer);
            model.addAttribute("user", buyer);
            model.addAttribute("tx", tx);
            return "buyer/transaction-detail";
        } catch (EntityValidationException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", "That transaction could not be found.");
            return "redirect:/buyer/dashboard";
        }
    }

    /**
     * Buyer cancels a still-pending request. The service enforces
     * buyer-only + INITIATED-only; any violation surfaces as the error
     * flash. Returns to the detail page either way.
     */
    @PostMapping("/transactions/{id}/cancel")
    public String cancelTransaction(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            transactionService.cancelTransaction(id, buyer);
            flash.addFlashAttribute("successMessage", "Transaction #" + id + " has been cancelled.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }


    /**
     * Buyer records consent to Local Dispatch for this transaction, then
     * returns to the detail page with a flash. Service-layer rules (mode,
     * status window, party) surface as the error flash.
     */
    @PostMapping("/transactions/{id}/consent")
    public String consentLocalDispatch(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            transactionService.recordBuyerDispatchConsent(id, buyer);
            flash.addFlashAttribute("successMessage",
                    "Your consent to Local Dispatch has been recorded.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }


    // ── Helpers ──────────────────────────────────────────────────────────

    private List<User> verifiedSellers() {
        return userRepository.findByRoleAndKycStatus(UserRole.SELLER, KycStatus.VERIFIED);
    }

    private static CreateTransactionRequest emptyRequest() {
        return new CreateTransactionRequest(null, "", "", null, null, null);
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