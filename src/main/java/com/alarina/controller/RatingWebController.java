package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.security.UserPrincipal;
import com.alarina.service.NotificationService;
import com.alarina.service.RatingService;
import com.alarina.service.TransactionService;
import com.alarina.service.UserService;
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
 * Browser-facing rating console (Thymeleaf), distinct from the JSON REST
 * {@link RatingController} at /api/ratings. This one renders pages and calls
 * RatingService directly, matching the rest of the server-rendered app.
 *
 * Routes:
 *   GET  /ratings/rate/{txId}     - the star-rating form (only if canRate)
 *   POST /ratings/rate/{txId}     - submit a rating (delegates to createRating)
 *   GET  /ratings/profile/{userId}- a user's reputation page (logged-in only;
 *                                   reviewer identities are NOT shown - the
 *                                   template renders role + score + comment,
 *                                   never the rater's name)
 *
 * Every rendering handler feeds the layout contract: user + unreadCount.
 */
@Controller
@RequestMapping("/ratings")
@PreAuthorize("isAuthenticated()")
public class RatingWebController {

    private final RatingService ratingService;
    private final TransactionService transactionService;
    private final UserService userService;
    private final NotificationService notificationService;

    public RatingWebController(RatingService ratingService,
                               TransactionService transactionService,
                               UserService userService,
                               NotificationService notificationService) {
        this.ratingService = ratingService;
        this.transactionService = transactionService;
        this.userService = userService;
        this.notificationService = notificationService;
    }

    /**
     * The star-rating form for a concluded transaction. Shown only when the
     * viewer may still rate it (a party, tx COMPLETED/REFUNDED, not already
     * rated in their direction) - the same canRate the button keys on. If they
     * can't, redirect back to the transaction detail rather than show a form the
     * write would reject.
     */
    @GetMapping("/rate/{txId}")
    public String rateForm(@PathVariable Long txId,
                           @AuthenticationPrincipal UserPrincipal principal,
                           Model model,
                           RedirectAttributes flash) {
        User me = principal.getUser();
        try {
            // findById(txId, viewer) enforces party membership already.
            Transaction tx = transactionService.findById(txId, me);
            if (!ratingService.canRate(txId, me)) {
                flash.addFlashAttribute("infoMessage",
                        "This transaction can't be rated right now.");
                return backToDetail(me, txId);
            }
            model.addAttribute("user", me);
            model.addAttribute("unreadCount",
                    notificationService.countUnreadForRecipient(me));
            model.addAttribute("tx", tx);
            // The other party's name - shown on the FORM only (the rater already
            // knows who they dealt with; masking here would be theater).
            User other = tx.getBuyer().getId().equals(me.getId())
                    ? tx.getSeller() : tx.getBuyer();
            model.addAttribute("otherParty", other);
            return "rating/rate-form";
        } catch (EntityValidationException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage",
                    "That transaction could not be found.");
            return "redirect:/notifications";
        }
    }

    /**
     * Receives the submitted rating and delegates to createRating, which
     * re-validates every rule server-side. On success, back to the transaction
     * detail with a thank-you; on any rule failure, back to the form with the
     * exact message.
     */
    @PostMapping("/rate/{txId}")
    public String submitRating(@PathVariable Long txId,
                               @AuthenticationPrincipal UserPrincipal principal,
                               @RequestParam int score,
                               @RequestParam(required = false) String comment,
                               RedirectAttributes flash) {
        User me = principal.getUser();
        try {
            ratingService.createRating(txId, me, score, comment);
            flash.addFlashAttribute("successMessage",
                    "Thank you - your rating has been submitted.");
            return backToDetail(me, txId);
        } catch (EntityValidationException | InvalidStateException
                 | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
            return "redirect:/ratings/rate/" + txId;
        }
    }

    /**
     * A user's reputation page: their own name, their average score and count,
     * and the list of reviews they've received - each shown as role + score +
     * comment + date, with the reviewer's identity withheld (the template does
     * not render rater names). Logged-in only (class-level @PreAuthorize).
     */
    @GetMapping("/profile/{userId}")
    public String profile(@PathVariable Long userId,
                          @AuthenticationPrincipal UserPrincipal principal,
                          Model model,
                          RedirectAttributes flash) {
        User me = principal.getUser();
        try {
            RatingService.UserRatingsResult result =
                    ratingService.getRatingsForUser(userId);
            model.addAttribute("user", me);
            model.addAttribute("unreadCount",
                    notificationService.countUnreadForRecipient(me));
            model.addAttribute("profileUser", result.user());
            model.addAttribute("ratings", result.ratings());
            model.addAttribute("averageScore", result.averageScore());
            model.addAttribute("ratingCount", result.ratings().size());
            return "rating/profile";
        } catch (EntityValidationException e) {
            flash.addFlashAttribute("errorMessage", "That user could not be found.");
            return "redirect:/notifications";
        }
    }

    /**
     * Back to the correct transaction-detail page for this user's role. Buyers
     * and sellers have separate detail routes; pick by which side of the tx they
     * are. Falls back to the buyer route if somehow neither (shouldn't happen,
     * since findById already gated party membership).
     */
    private String backToDetail(User me, Long txId) {
        try {
            Transaction tx = transactionService.findById(txId, me);
            if (tx.getSeller().getId().equals(me.getId())) {
                return "redirect:/seller/transactions/" + txId;
            }
            return "redirect:/buyer/transactions/" + txId;
        } catch (EntityValidationException | AccessDeniedException e) {
            return "redirect:/buyer/transactions/" + txId;
        }
    }
}