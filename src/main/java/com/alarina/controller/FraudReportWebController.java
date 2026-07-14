package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.FraudCategory;
import com.alarina.security.UserPrincipal;
import com.alarina.service.FraudReportService;
import com.alarina.service.NotificationService;
import com.alarina.service.TransactionService;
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
 * The reporter's side of fraud reporting: the form and its submission.
 * Admin-facing views live in AdminController.
 */
@Controller
@RequestMapping("/fraud")
@PreAuthorize("isAuthenticated()")
public class FraudReportWebController {

    private final FraudReportService fraudReportService;
    private final TransactionService transactionService;
    private final NotificationService notificationService;

    public FraudReportWebController(FraudReportService fraudReportService,
                                    TransactionService transactionService,
                                    NotificationService notificationService) {
        this.fraudReportService = fraudReportService;
        this.transactionService = transactionService;
        this.notificationService = notificationService;
    }

    /** The report form. Shown only if they may still report this transaction. */
    @GetMapping("/report/{txId}")
    public String reportForm(@PathVariable Long txId,
                             @AuthenticationPrincipal UserPrincipal principal,
                             Model model,
                             RedirectAttributes flash) {
        User me = principal.getUser();
        try {
            Transaction tx = transactionService.findById(txId, me);
            if (!fraudReportService.canReport(txId, me)) {
                flash.addFlashAttribute("infoMessage",
                        "You have already reported this transaction.");
                return backToDetail(me, tx);
            }
            User other = tx.getBuyer().getId().equals(me.getId())
                    ? tx.getSeller() : tx.getBuyer();

            model.addAttribute("user", me);
            model.addAttribute("unreadCount",
                    notificationService.countUnreadForRecipient(me));
            model.addAttribute("tx", tx);
            model.addAttribute("otherParty", other);
            model.addAttribute("categories", FraudCategory.values());
            return "fraud/report-form";
        } catch (EntityValidationException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", "That transaction could not be found.");
            return "redirect:/notifications";
        }
    }

    /** Submit the report. The service re-validates every rule. */
    @PostMapping("/report/{txId}")
    public String submitReport(@PathVariable Long txId,
                               @AuthenticationPrincipal UserPrincipal principal,
                               @RequestParam(required = false) FraudCategory category,
                               @RequestParam(required = false) String details,
                               RedirectAttributes flash) {
        User me = principal.getUser();
        try {
            fraudReportService.fileReport(txId, me, category, details);
            flash.addFlashAttribute("successMessage",
                    "Your report has been sent to our administrators. The other party "
                            + "will not be told that you reported them.");
            Transaction tx = transactionService.findById(txId, me);
            return backToDetail(me, tx);
        } catch (EntityValidationException | InvalidStateException
                 | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
            return "redirect:/fraud/report/" + txId;
        }
    }

    /** Back to the correct detail page for this user's side of the transaction. */
    private String backToDetail(User me, Transaction tx) {
        if (tx.getSeller().getId().equals(me.getId())) {
            return "redirect:/seller/transactions/" + tx.getId();
        }
        return "redirect:/buyer/transactions/" + tx.getId();
    }
}