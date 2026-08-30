package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.*;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.ReturnShippingMethod;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.security.UserPrincipal;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.service.CancellationService;
import com.alarina.service.DisputeService;
import com.alarina.service.ReturnService;
import com.alarina.service.TransactionFeeService;
import com.alarina.service.InviteService;
import com.alarina.service.TransactionService;
import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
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
import com.alarina.controller.dto.DispatchRequest;
import com.alarina.service.EscrowEngineService;
import org.springframework.web.bind.annotation.ModelAttribute;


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

    /** Clock zone for deadline comparisons — matches the escrow engine. */
    private static final ZoneId WAT = ZoneId.of("Africa/Lagos");

    private final TransactionService transactionService;
    private final TransactionFeeService feeService;
    private final EscrowEngineService escrowEngineService;
    private final com.alarina.repository.DeliveryConfirmationRepository deliveryConfirmationRepository;
    private final com.alarina.repository.ReturnRequestRepository returnRequestRepository;
    private final com.alarina.repository.UserRepository userRepository;
    private final com.alarina.service.NotificationService notificationService;
    private final DisputeService disputeService;
    private final CancellationService cancellationService;
    private final ReturnService returnService;
    private final com.alarina.service.EvidenceService evidenceService;
    private final com.alarina.web.TransactionBadgeHelper txBadge;
    private final com.alarina.service.RatingService ratingService;
    private final com.alarina.service.FraudReportService fraudReportService;
    private final InviteService inviteService;

    public SellerController(TransactionService transactionService,
                            TransactionFeeService feeService,
                            EscrowEngineService escrowEngineService,
                            DisputeService disputeService,
                            CancellationService cancellationService,
                            ReturnService returnService,
                            com.alarina.service.EvidenceService evidenceService,
                            com.alarina.web.TransactionBadgeHelper txBadge,
                            com.alarina.service.RatingService ratingService,
                            com.alarina.service.FraudReportService fraudReportService,
                            com.alarina.repository.DeliveryConfirmationRepository deliveryConfirmationRepository,
                            com.alarina.repository.ReturnRequestRepository returnRequestRepository,
                            com.alarina.repository.UserRepository userRepository,
                            com.alarina.service.NotificationService notificationService,
                            InviteService inviteService) {
        this.transactionService = transactionService;
        this.feeService = feeService;
        this.escrowEngineService = escrowEngineService;
        this.disputeService = disputeService;
        this.cancellationService = cancellationService;
        this.returnService = returnService;
        this.evidenceService = evidenceService;
        this.txBadge = txBadge;
        this.ratingService = ratingService;
        this.fraudReportService = fraudReportService;
        this.deliveryConfirmationRepository = deliveryConfirmationRepository;
        this.returnRequestRepository = returnRequestRepository;
        this.userRepository = userRepository;
        this.notificationService = notificationService;
        this.inviteService = inviteService;
    }

    /** Bare /seller → canonical dashboard URL. */
    @GetMapping
    public String sellerRoot() {
        return "redirect:/seller/dashboard";
    }

    /**
     * The seller's received transaction invites (pending), newest first. Each
     * links to its review page, where the seller accepts or declines. This is
     * where an invite notification brings them.
     */
    @GetMapping("/invites")
    public String receivedInvites(@AuthenticationPrincipal UserPrincipal principal,
                                  Model model) {
        User seller = principal.getUser();
        List<com.alarina.model.entity.TransactionInvite> invites =
                inviteService.listInbox(seller);

        java.util.Map<Long, String> inviteUrls = new java.util.HashMap<>();
        for (com.alarina.model.entity.TransactionInvite inv : invites) {
            if (inv.getToken() != null) {
                inviteUrls.put(inv.getId(), inviteService.inviteUrl(inv.getToken()));
            }
        }

        model.addAttribute("user", seller);
        model.addAttribute("invites", invites);
        model.addAttribute("inviteUrls", inviteUrls);
        return "seller/invites";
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
        long refundedCount = transactions.stream()
                .filter(t -> t.getStatus() == TransactionStatus.REFUNDED)
                .count();
        long cancelledCount = transactions.stream()
                .filter(t -> t.getStatus() == TransactionStatus.CANCELLED)
                .count();
        long rejectedCount = transactions.stream()
                .filter(t -> t.getStatus() == TransactionStatus.REJECTED)
                .count();
        model.addAttribute("user", seller);
        model.addAttribute("transactions", transactions);
        model.addAttribute("totalCount", transactions.size());
        model.addAttribute("pendingAcceptanceCount", pendingAcceptanceCount);
        model.addAttribute("activeCount", activeCount);
        model.addAttribute("completedCount", completedCount);
        model.addAttribute("refundedCount", refundedCount);
        model.addAttribute("cancelledCount", cancelledCount);
        model.addAttribute("rejectedCount", rejectedCount);
        model.addAttribute("overlayMap", buildOverlayMap(seller));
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

            // Platform-fee state (Phase 7 fee restructure): whether the seller has
            // paid their platform fee as a confirmed charge. THE shared predicate —
            // the same fact confirmDispatch's gate and completeInternal's
            // discriminator read — so the fee card, the Dispatch button's enabled
            // state, and the server gate can never disagree. Drives the fee card
            // (shown when false) and the Dispatch card (shown when true).
            model.addAttribute("sellerPlatformFeePaid", escrowEngineService.hasConfirmedSellerPlatformFee(tx));

            // Dispute context for the inline dispute card — mirrors the buyer
            // page. "Active" (OPEN or UNDER_REVIEW) hides the Dispatch card and
            // the raise form; a RESOLVED/CLOSED dispute renders read-only.
            Optional<Dispute> latestDispute = disputeService.latestDisputeForTransaction(tx);
            boolean disputeActive = latestDispute
                    .map(d -> d.getStatus() == DisputeStatus.OPEN
                            || d.getStatus() == DisputeStatus.UNDER_REVIEW
                            || d.getStatus() == DisputeStatus.DEFERRED)
                    .orElse(false);
            model.addAttribute("dispute", latestDispute.orElse(null));
            model.addAttribute("disputeActive", disputeActive);
            model.addAttribute("sellerCanRaiseDispute", sellerMayRaiseDispute(tx));
            model.addAttribute("disputeMessages",
                    latestDispute.map(disputeService::messagesForDispute).orElse(List.of()));

            // Proof-upload (forward leg): evidence on the dispute (empty when none).
            model.addAttribute("disputeEvidenceFiles",
                    latestDispute.map(d -> evidenceService.listForDispute(d.getId()))
                            .orElse(List.of()));

            // obs 2/3: status-badge overlay, same predicates as the dashboard.
            boolean overlayDisputed = disputeService.activeDisputeForTransaction(tx).isPresent();

            // Mutual-cancellation context — mirrors the buyer page.
            Optional<CancellationRequest> pendingCancel =
                    cancellationService.findPendingForTransaction(tx);
            boolean cancelRequestByMe = pendingCancel
                    .map(r -> r.getRequester().getId().equals(seller.getId()))
                    .orElse(false);
            model.addAttribute("cancelRequest", pendingCancel.orElse(null));
            model.addAttribute("cancelRequestPending", pendingCancel.isPresent());
            model.addAttribute("cancelRequestByMe", cancelRequestByMe);
            model.addAttribute("canRequestCancel",
                    cancellationService.canRequestCancellation(tx, seller));
            model.addAttribute("declinedCancelRequest",
                    cancellationService.latestDeclinedRequestByRequester(tx, seller).orElse(null));

            // Return context for the inline return card (Section 4.2). Mirrors the
            // buyer page: the latest return on this tx (any status) drives a
            // state-based card, with a dispute-mandated flag and the logistics
            // carrier details for the accepted/shipped/received states.
            Optional<ReturnService.ReturnSummary> returnSummary =
                    returnService.latestReturnForTransaction(tx);
            model.addAttribute("returnRequest",
                    returnSummary.map(ReturnService.ReturnSummary::request).orElse(null));
            model.addAttribute("returnFromDispute",
                    returnSummary.map(ReturnService.ReturnSummary::fromDispute).orElse(false));

            // Countdown/banner data (Stage 6) — the SAME shared computation the buyer
            // detail page uses, so both pages show identical countdowns.
            model.addAttribute("countdown", escrowEngineService.countdownFor(tx));
            model.addAttribute("returnLogistics",
                    returnSummary.map(ReturnService.ReturnSummary::logistics).orElse(null));
            model.addAttribute("returnFeeOwed",
                    returnSummary.map(ReturnService.ReturnSummary::feeOwed).orElse(false));

            // Pickup collection-code lock state (PICKUP - seller is the enterer,
            // same DeliveryConfirmation counter as the buyer's forward leg).
            boolean collectionCodeLocked = false;
            boolean collectionUnlockRequested = false;
            if (tx.getDeliveryMode().name().equals("PICKUP")) {
                java.util.Optional<com.alarina.model.entity.DeliveryConfirmation> dcOpt =
                        deliveryConfirmationRepository.findByTransactionId(id);
                if (dcOpt.isPresent()) {
                    com.alarina.model.entity.DeliveryConfirmation dc = dcOpt.get();
                    collectionCodeLocked = dc.getFailedAttempts()
                            >= com.alarina.config.EscrowConstants.MAX_WRONG_CODE_ATTEMPTS;
                    collectionUnlockRequested = Boolean.TRUE.equals(dc.getUnlockRequested());
                }
            }
            model.addAttribute("collectionCodeLocked", collectionCodeLocked);
            model.addAttribute("collectionUnlockRequested", collectionUnlockRequested);

            // The DeliveryConfirmation for this transaction (LOCAL_DISPATCH), exposed
            // to the template so the seller's identity-code card can read
            // confirmation.identityCode. Separate from the PICKUP block above (that
            // path is gated on PICKUP); null for other modes or when no row exists.
            com.alarina.model.entity.DeliveryConfirmation confirmationForView = null;
            if (tx.getDeliveryMode().name().equals("LOCAL_DISPATCH")) {
                java.util.Optional<com.alarina.model.entity.DeliveryConfirmation> ldOpt =
                        deliveryConfirmationRepository.findByTransactionId(id);
                if (ldOpt.isPresent()) {
                    confirmationForView = ldOpt.get();
                }
            }
            model.addAttribute("confirmation", confirmationForView);

            // Return collection-code lock state (LOCAL_DISPATCH return - seller is
            // the enterer, on the ReturnRequest counter).
            ReturnRequest rrForLock = returnSummary
                    .map(ReturnService.ReturnSummary::request).orElse(null);
            boolean returnCodeLocked = false;
            boolean returnUnlockRequested = false;
            if (rrForLock != null) {
                Integer rc = rrForLock.getReturnCodeFailedAttempts();
                returnCodeLocked = rc != null
                        && rc >= com.alarina.config.EscrowConstants.MAX_WRONG_CODE_ATTEMPTS;
                returnUnlockRequested = Boolean.TRUE.equals(rrForLock.getReturnUnlockRequested());
            }
            model.addAttribute("returnCodeLocked", returnCodeLocked);
            model.addAttribute("returnUnlockRequested", returnUnlockRequested);

            // Proof-upload: evidence on the return (empty list when none). The
            // uploader is join-fetched so the template can name them.
            model.addAttribute("evidenceFiles",
                    returnSummary.map(s -> evidenceService.listForReturn(s.request().getId()))
                            .orElse(List.of()));

            // obs 2/3: complete the overlay — in-progress return set, not
            // returnRequest != null (which would fire for a COMPLETED return).
            boolean overlayAwaitingReturn = returnSummary
                    .map(s -> ReturnService.IN_PROGRESS_RETURN_STATUSES.contains(
                            s.request().getStatus()))
                    .orElse(false);
            model.addAttribute("badgeOverlay",
                    txBadge.overlay(overlayDisputed, overlayAwaitingReturn));

            // Stage 2 / 2c: the seller's cure-window deadline for a buyer's
            // seller-won't-confirm report. Read straight from the PERSISTED,
            // mutable field — the single source the force-complete gate also reads,
            // and which a delivery-hold lift restarts fresh. The old inline
            // (reportedAt + RETURN_CURE_WINDOW_HOURS) computation is retired here:
            // recomputing while the lift shifts the persisted field would let the
            // countdown and the gate drift (obs-19 rule). Null unless a report
            // exists; the template ticker only renders when non-null.
            java.time.Instant sellerWontConfirmCureDeadline = returnSummary
                    .map(ReturnService.ReturnSummary::request)
                    .map(ReturnRequest::getSellerWontConfirmCureDeadline)
                    .orElse(null);
            model.addAttribute("sellerWontConfirmCureDeadline", sellerWontConfirmCureDeadline);

            // Stage 2c: the active delivery hold (if any) for the both-party hold
            // notice in the IN_TRANSIT return branch. Null when no hold is active.
            java.time.Instant returnHoldUntil = returnSummary
                    .map(ReturnService.ReturnSummary::request)
                    .map(ReturnRequest::getReturnHoldUntil)
                    .orElse(null);
            model.addAttribute("returnHoldUntil", returnHoldUntil);

            // Obs 11 follow-on (15-min grace gate): mirror of the buyer-side
            // passthrough so the seller sees the same countdown. reportEligibleAt =
            // return createdAt + grace (only for a REQUESTED return; null otherwise);
            // reportGraceElapsed = has it passed. The seller has no report button —
            // only the countdown alert, nudging them to accept before the window
            // opens for the buyer.
            java.time.Instant reportEligibleAt = returnSummary
                    .map(ReturnService.ReturnSummary::request)
                    .filter(r -> r.getStatus() == com.alarina.model.enums.ReturnStatus.REQUESTED)
                    .map(r -> r.getCreatedAt().plus(java.time.Duration.ofMinutes(
                            com.alarina.config.EscrowConstants.RETURN_REPORT_GRACE_MINUTES)))
                    .orElse(null);
            model.addAttribute("reportEligibleAt", reportEligibleAt);
            model.addAttribute("reportGraceElapsed",
                    reportEligibleAt != null && !java.time.Instant.now().isBefore(reportEligibleAt));

            // Bilateral rating: whether this seller may rate now (a party, tx
            // COMPLETED/REFUNDED, not already rated), the ratings already on this
            // tx (to show "you rated N stars" once done), and each party's average
            // score for the inline star beside their name (placement b).
            model.addAttribute("canRate", ratingService.canRate(id, seller));
            model.addAttribute("txRatings", ratingService.ratingsForTransaction(id));
            model.addAttribute("buyerAvgScore", ratingService.averageFor(tx.getBuyer().getId()));

            // Fraud reporting: whether this seller may still report the other
            // party on this transaction, and their own report if they filed one
            // (so the page shows its status instead of the link).
            model.addAttribute("canReport", fraudReportService.canReport(id, seller));
            model.addAttribute("myFraudReport",
                    fraudReportService.myReportFor(id, seller).orElse(null));
            model.addAttribute("sellerAvgScore", ratingService.averageFor(tx.getSeller().getId()));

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
        // Payout gate (friendly pre-flight): send a seller with no verified payout
        // account to the Payout Account page instead of surfacing the service's
        // raw error. The service (acceptTransaction) remains the real guard behind
        // this — this only improves the message and destination.
        if (seller.getPaystackRecipientCode() == null) {
            flash.addFlashAttribute("errorMessage",
                    "Please set up your payout account before accepting a transaction. "
                            + "Add and verify your bank account below, then try again.");
            return "redirect:/seller/bank-account";
        }
        try {
            transactionService.acceptTransaction(id, seller);
            flash.addFlashAttribute("successMessage",
                    "Transaction ID: " + id + " accepted. The buyer has been notified to fund the escrow. Once the escrow is funded, you'll be prompted to dispatch the item.");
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
            flash.addFlashAttribute("successMessage", "Transaction ID: " + id + " has been rejected.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller unilaterally cancels an ACCEPTED-but-unfunded transaction. The
     * service permits this only while INITIATED (buyer-only) or ACCEPTED
     * (either party); from PAID onwards the seller must use the mutual
     * cancellation-request flow or a dispute.
     */
    @PostMapping("/transactions/{id}/cancel")
    public String cancelTransaction(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    @RequestParam(value = "reason", required = false) String reason,
                                    RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            transactionService.cancelTransaction(id, seller, reason);
            flash.addFlashAttribute("successMessage", "Transaction ID: " + id + " has been cancelled.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller requests a mutual cancellation of a funded (PAID) transaction. The
     * buyer accepts (full refund + CANCELLED) or declines (the seller's
     * remaining lever is a dispute).
     */
    @PostMapping("/transactions/{id}/cancel-request")
    public String requestCancellation(@AuthenticationPrincipal UserPrincipal principal,
                                      @PathVariable Long id,
                                      @RequestParam(value = "reason", required = false) String reason,
                                      RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            cancellationService.requestCancellation(id, seller, reason);
            flash.addFlashAttribute("successMessage",
                    "Cancellation requested for Transaction ID: " + id
                            + ". The buyer has been notified to accept or decline.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /** Seller accepts the buyer's cancellation request → full refund + CANCELLED. */
    @PostMapping("/transactions/{id}/cancel-accept")
    public String acceptCancellation(@AuthenticationPrincipal UserPrincipal principal,
                                     @PathVariable Long id,
                                     RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            cancellationService.acceptCancellation(id, seller);
            flash.addFlashAttribute("successMessage",
                    "Cancellation accepted for Transaction ID: " + id
                            + ". The buyer has been refunded in full.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /** Seller declines the buyer's cancellation request. */
    @PostMapping("/transactions/{id}/cancel-decline")
    public String declineCancellation(@AuthenticationPrincipal UserPrincipal principal,
                                      @PathVariable Long id,
                                      @RequestParam(value = "reason", required = false) String reason,
                                      RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            cancellationService.declineCancellation(id, seller, reason);
            flash.addFlashAttribute("successMessage",
                    "Cancellation request declined for Transaction ID: " + id + ".");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /** Seller withdraws their own pending cancellation request. */
    @PostMapping("/transactions/{id}/cancel-withdraw")
    public String withdrawCancellation(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            cancellationService.withdrawCancellation(id, seller);
            flash.addFlashAttribute("successMessage",
                    "Your cancellation request for Transaction ID: " + id + " has been withdrawn.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller records consent to Local Dispatch (S3.1b). Delegates to the
     * TransactionService, which gates on LOCAL_DISPATCH + (ACCEPTED|PAID)
     * and performs the atomic both-parties flip. Restored after being
     * dropped from the S3.4 full-file rewrite.
     */
    @PostMapping("/transactions/{id}/consent")
    public String consentLocalDispatch(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            transactionService.recordSellerDispatchConsent(id, seller);
            flash.addFlashAttribute("successMessage",
                    "You have consented to Local Dispatch for Transaction ID: " + id + ".");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller marks the item dispatched (PAID → DISPATCHED). For
     * LOCAL_DISPATCH the bound DispatchRequest carries carrier details
     * (validated in the service) and a delivery code is generated and
     * sent to the buyer; for other modes the body is empty and ignored.
     * confirmDispatch also enforces the mutual-consent gate for
     * LOCAL_DISPATCH.
     */
    @PostMapping("/transactions/{id}/dispatch")
    public String dispatchTransaction(@AuthenticationPrincipal UserPrincipal principal,
                                      @PathVariable Long id,
                                      @ModelAttribute DispatchRequest dispatchRequest,
                                      @RequestParam(value = "trackingNumber", required = false) String trackingNumber,
                                      @RequestParam(value = "courierName", required = false) String courierName,
                                      RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            escrowEngineService.confirmDispatch(id, seller, dispatchRequest, trackingNumber, courierName);
            flash.addFlashAttribute("successMessage",
                    "Item marked as dispatched for Transaction ID: " + id + "." + "The buyer has been notified that the item is on its way");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller pays their platform fee.
     * The platform-fee analogue of the buyer's fund endpoint: delegates to
     * EscrowEngineService.initiateSellerPlatformFee, which gates (seller, PAID, no
     * confirmed fee already), creates a PENDING SELLER_PLATFORM_FEE Payment, and returns
     * the Paystack hosted-checkout URL. We redirect the seller's browser there;
     * nothing is recorded until the webhook/callback confirms the charge, and only
     * then does the Dispatch action unlock. A gateway failure surfaces as an error.
     */
    @PostMapping("/transactions/{id}/pay-platform-fee")
    public String paySellerPlatformFee(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            String checkoutUrl = escrowEngineService.initiateSellerPlatformFee(id, seller);
            return "redirect:" + checkoutUrl;
        } catch (com.alarina.exception.PaymentGatewayException e) {
            flash.addFlashAttribute("errorMessage",
                    "We couldn't start the platform-fee payment just now. Please try again in a moment.");
            return "redirect:/seller/transactions/" + id;
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
            return "redirect:/seller/transactions/" + id;
        }
    }

    /**
     * Seller confirms in-person collection of a PICKUP transaction by entering
     * the buyer's collection code, completing the transaction and releasing the
     * escrow. The escrow engine verifies the code and the PICKUP + DISPATCHED
     * state, and blocks while a dispute is active.
     */
    @PostMapping("/transactions/{id}/confirm-collection")
    public String confirmCollection(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    @RequestParam("collectionCode") String collectionCode,
                                    HttpServletRequest request,
                                    RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            escrowEngineService.confirmPickupCollection(id, seller, collectionCode,
                    request.getRemoteAddr());
            flash.addFlashAttribute("successMessage",
                    "Collection confirmed for Transaction ID: " + id
                            + ". The escrow has been released to you.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller raises a dispute against the transaction — e.g. the buyer is
     * sitting on a delivered item without confirming receipt. Permitted in
     * the disputable states (PAID through COMPLETED/REFUNDED); the service
     * verifies party membership and blocks a second active dispute. The
     * buyer is notified and an admin reviews.
     */
    @PostMapping("/transactions/{id}/dispute")
    public String raiseDispute(@AuthenticationPrincipal UserPrincipal principal,
                               @PathVariable Long id,
                               @RequestParam("reason") String reason,
                               RedirectAttributes flash) {
        User seller = principal.getUser();
        if (reason == null || reason.isBlank()) {
            flash.addFlashAttribute("errorMessage",
                    "Please describe the problem before raising a dispute.");
            return "redirect:/seller/transactions/" + id;
        }
        // Enforce the seller-raise timing rule server-side (the template also
        // hides the form): dispatched AND past the delivery deadline.
        Transaction tx;
        try {
            tx = transactionService.findById(id, seller);
        } catch (EntityValidationException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", "That transaction could not be found.");
            return "redirect:/seller/transactions/" + id;
        }
        if (!sellerMayRaiseDispute(tx)) {
            flash.addFlashAttribute("errorMessage",
                    "You can raise a dispute before the item ships, or once it has been "
                            + "dispatched and the delivery deadline has passed without the buyer "
                            + "confirming receipt.");
            return "redirect:/seller/transactions/" + id;
        }
        try {
            // null reasonType: seller disputes carry no delivered-signal (their
            // grounds are "buyer won't confirm", not an item-condition claim).
            // Downstream treats null as the pre-obs-9 fall-through.
            disputeService.createDispute(id, seller, reason.trim(), null);
            flash.addFlashAttribute("successMessage",
                    "Dispute raised for Transaction ID: " + id
                            + ". The other party has been notified and an admin will review it.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller responds to a dispute the buyer raised, giving their side so the
     * admin hears both. Only the non-raising party, only while the dispute is
     * active; deliberately NOT gated by the delivery deadline, so a seller who
     * can't yet raise a dispute can still answer one. The service enforces it.
     */
    @PostMapping("/transactions/{id}/dispute-respond")
    public String respondToDispute(@AuthenticationPrincipal UserPrincipal principal,
                                   @PathVariable Long id,
                                   @RequestParam("response") String response,
                                   RedirectAttributes flash) {
        User seller = principal.getUser();
        if (response == null || response.isBlank()) {
            flash.addFlashAttribute("errorMessage", "Please write your response before submitting.");
            return "redirect:/seller/transactions/" + id;
        }
        try {
            disputeService.respondToDispute(id, seller, response);
            flash.addFlashAttribute("successMessage",
                    "Your response has been added to the dispute for Transaction ID: " + id
                            + ". An admin will review both sides.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller adds a message to the active dispute's thread (obs 14). Either party
     * can post while the dispute is active; messages accumulate so the admin sees
     * the full history. The service enforces party membership and an active dispute.
     */
    @PostMapping("/transactions/{id}/dispute-message")
    public String addDisputeMessage(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    @RequestParam("message") String message,
                                    RedirectAttributes flash) {
        User seller = principal.getUser();
        if (message == null || message.isBlank()) {
            flash.addFlashAttribute("errorMessage", "Please write a message before submitting.");
            return "redirect:/seller/transactions/" + id;
        }
        try {
            disputeService.addMessage(id, seller, message);
            flash.addFlashAttribute("successMessage",
                    "Your message has been added to the dispute for Transaction ID: " + id + ".");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller acknowledges a dispute the buyer raised — "I have no further
     * response, proceed to resolution" (obs 19). Clears the response gate so an
     * admin can resolve without waiting out the window. The service guards it to
     * the counterparty and handles an already-responded click idempotently.
     */
    @PostMapping("/transactions/{id}/dispute-acknowledge")
    public String acknowledgeDispute(@AuthenticationPrincipal UserPrincipal principal,
                                     @PathVariable Long id,
                                     RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            disputeService.acknowledgeDispute(id, seller);
            flash.addFlashAttribute("successMessage",
                    "Your acknowledgement has been recorded for the dispute on transaction ID: "
                            + id + ". An admin can now resolve it.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller accepts a return by providing their return details
     * (REQUESTED → ACCEPTED): address, contact phone, and preferred shipping
     * method. Composed into the single returnAddress field — 4.2 keeps one
     * column; 4.3 promotes phone/method to structured fields when the fee
     * handshake needs the method as data. The buyer is the shipper and records
     * the carrier at ship-time. For a dispute-mandated return the service
     * blocks rejection, so accepting is the seller's only move here.
     */
    @PostMapping("/transactions/{id}/return-accept")
    public String acceptReturn(@AuthenticationPrincipal UserPrincipal principal,
                               @PathVariable Long id,
                               @RequestParam("returnId") Long returnId,
                               @RequestParam("returnAddress") String returnAddress,
                               @RequestParam("sellerPhone") String sellerPhone,
                               @RequestParam("shippingMethod") String shippingMethod,
                               RedirectAttributes flash) {
        User seller = principal.getUser();
        if (returnAddress == null || returnAddress.isBlank()
                || sellerPhone == null || sellerPhone.isBlank()
                || shippingMethod == null || shippingMethod.isBlank()) {
            flash.addFlashAttribute("errorMessage",
                    "Please provide the return address, a contact phone number, and a "
                            + "preferred shipping method.");
            return "redirect:/seller/transactions/" + id;
        }
        if (returnAddress.trim().length() > 500) {
            flash.addFlashAttribute("errorMessage",
                    "That return address is too long — please shorten it.");
            return "redirect:/seller/transactions/" + id;
        }
        ReturnShippingMethod method;
        try {
            method = ReturnShippingMethod.valueOf(shippingMethod.trim());
        } catch (IllegalArgumentException e) {
            flash.addFlashAttribute("errorMessage",
                    "Please choose a valid shipping method.");
            return "redirect:/seller/transactions/" + id;
        }
        try {
            returnService.acceptReturn(returnId, seller, returnAddress, sellerPhone, method);
            flash.addFlashAttribute("successMessage",
                    "Return accepted for Transaction ID: " + id
                            + ". The buyer can now ship the item back to your address.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller confirms receipt of a returned item (IN_TRANSIT → COMPLETED). For a
     * dispute-mandated return this is the step that finally flips the escrow and
     * the transaction to REFUNDED; for a voluntary return only the escrow flips.
     * Section 4.2.
     */
    @PostMapping("/transactions/{id}/return-confirm")
    public String confirmReturn(@AuthenticationPrincipal UserPrincipal principal,
                                @PathVariable Long id,
                                @RequestParam("returnId") Long returnId,
                                @RequestParam(value = "collectionCode", required = false) String collectionCode,
                                HttpServletRequest request,
                                RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            returnService.confirmReceived(returnId, seller, collectionCode,
                    request.getRemoteAddr());
            flash.addFlashAttribute("successMessage",
                    "Return receipt confirmed for Transaction ID: " + id
                            + ". The buyer's refund is being processed.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller requests an admin unlock of a locked PICKUP collection code (the
     * seller is the enterer for pickup; same DeliveryConfirmation counter as the
     * buyer's forward leg). Three guards: party, locked-state, not-already-
     * requested.
     */
    @PostMapping("/transactions/{id}/request-unlock-collection")
    public String requestUnlockCollection(@AuthenticationPrincipal UserPrincipal principal,
                                          @PathVariable Long id, RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            Transaction tx = transactionService.findById(id, seller);
            com.alarina.model.entity.DeliveryConfirmation dc =
                    deliveryConfirmationRepository.findByTransactionId(id)
                            .orElseThrow(() -> new EntityValidationException(
                                    "No delivery confirmation for this transaction."));
            if (dc.getFailedAttempts()
                    < com.alarina.config.EscrowConstants.MAX_WRONG_CODE_ATTEMPTS) {
                throw new InvalidStateException("This code isn't locked.");
            }
            if (Boolean.TRUE.equals(dc.getUnlockRequested())) {
                throw new InvalidStateException(
                        "An unlock request is already pending for this code.");
            }
            dc.setUnlockRequested(true);
            deliveryConfirmationRepository.save(dc);
            for (User admin : userRepository.findByRole(com.alarina.model.enums.UserRole.ADMIN)) {
                notificationService.createInAppNotification(admin,
                        "Collection code unlock requested",
                        "Seller " + seller.getFullName() + " is locked out of the collection "
                                + "code on Transaction ID: " + id + " and has requested an unlock.");
            }
            flash.addFlashAttribute("successMessage",
                    "Unlock request sent. An admin will review it shortly.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller requests an admin unlock of a locked return collection code (the
     * seller enters it to confirm receipt of a returned item). Three guards:
     * party, locked-state, not-already-requested.
     */
    @PostMapping("/transactions/{id}/request-unlock-return")
    public String requestUnlockReturn(@AuthenticationPrincipal UserPrincipal principal,
                                      @PathVariable Long id,
                                      @RequestParam("returnId") Long returnId,
                                      RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            Transaction tx = transactionService.findById(id, seller);
            ReturnRequest rr = returnRequestRepository.findById(returnId)
                    .orElseThrow(() -> new EntityValidationException("Return not found."));
            if (!rr.getTransaction().getId().equals(tx.getId())) {
                throw new EntityValidationException("That return isn't on this transaction.");
            }
            Integer rc = rr.getReturnCodeFailedAttempts();
            if (rc == null
                    || rc < com.alarina.config.EscrowConstants.MAX_WRONG_CODE_ATTEMPTS) {
                throw new InvalidStateException("This code isn't locked.");
            }
            if (Boolean.TRUE.equals(rr.getReturnUnlockRequested())) {
                throw new InvalidStateException(
                        "An unlock request is already pending for this code.");
            }
            rr.setReturnUnlockRequested(true);
            returnRequestRepository.save(rr);
            for (User admin : userRepository.findByRole(com.alarina.model.enums.UserRole.ADMIN)) {
                notificationService.createInAppNotification(admin,
                        "Return code unlock requested",
                        "Seller " + seller.getFullName() + " is locked out of the return "
                                + "collection code on Transaction ID: " + id
                                + " and has requested an unlock.");
            }
            flash.addFlashAttribute("successMessage",
                    "Unlock request sent. An admin will review it shortly.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }


    @PostMapping("/transactions/{id}/return-report-wrong-item")
    public String reportWrongItem(@AuthenticationPrincipal UserPrincipal principal,
                                  @PathVariable Long id,
                                  @RequestParam("returnId") Long returnId,
                                  @RequestParam(value = "note", required = false) String note,
                                  RedirectAttributes flash) {
        try {
            returnService.reportWrongItem(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Wrong-item report submitted for Transaction ID: " + id
                            + ". An admin will review it — don't confirm receipt.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller reports that the returned item hasn't reached them (Stage 2c
     * hardening) — courier delay, the proactive complement to the buyer's
     * seller-won't-confirm report. This is the TRIGGER that unlocks the admin
     * delivery-hold lever; it does not place a hold itself. Service gates it to
     * a mandated return in IN_TRANSIT, refuses if a wrong-item report exists
     * (wrong-item presupposes arrival), and is idempotent. Mirrors the
     * wrong-item handler's shape.
     */
    @PostMapping("/transactions/{id}/return-report-not-arrived")
    public String reportReturnNotArrived(@AuthenticationPrincipal UserPrincipal principal,
                                         @PathVariable Long id,
                                         @RequestParam("returnId") Long returnId,
                                         @RequestParam(value = "note", required = false) String note,
                                         RedirectAttributes flash) {
        try {
            returnService.reportReturnNotArrived(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Not-arrived report submitted for Transaction ID: " + id
                            + ". An admin may allow extra time for the courier before any refund "
                            + "decision.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller reports that the buyer never shipped the mandated return (Stage 1b,
     * report-window redesign). Non-performance report — distinct from the
     * wrong-item report above: that one contests the returned item's identity
     * (→ admin re-judgment); this one reports the buyer hasn't shipped at all
     * (→ starts the buyer's cure window; if it elapses without a shipment the
     * admin may void the return). Service gates it to a mandated return in
     * ACCEPTED with no prior report. Mirrors the wrong-item handler's shape.
     */
    @PostMapping("/transactions/{id}/return-report-not-shipped")
    public String reportBuyerNeverShipped(@AuthenticationPrincipal UserPrincipal principal,
                                          @PathVariable Long id,
                                          @RequestParam("returnId") Long returnId,
                                          @RequestParam(value = "note", required = false) String note,
                                          RedirectAttributes flash) {
        try {
            returnService.reportBuyerNeverShipped(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Report submitted for Transaction ID: " + id
                            + ". The buyer has been asked to ship the item back within the cure "
                            + "window; if they don't, an admin may void the return.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller contests a buyer's seller-never-accepted report (Stage 2c
     * hardening) — asserts they did/will provide a return address, or that the
     * buyer is the blocker. This is the ROUTE SWITCH that moves the keep-both
     * lever from the silence route to the admin-adjudicated route; it does not
     * decide anything (contest buys a hearing, not a veto). Service gates it to a
     * mandated return in REQUESTED with a report pending, and is idempotent.
     */
    @PostMapping("/transactions/{id}/return-contest-acceptance")
    public String contestNeverAccepted(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       @RequestParam("returnId") Long returnId,
                                       @RequestParam(value = "note", required = false) String note,
                                       RedirectAttributes flash) {
        try {
            returnService.contestNeverAccepted(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Your contest has been submitted for Transaction ID: " + id
                            + ". An admin will review both sides and decide.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }



    /**
     * Seller records the agreed return-shipping fee (first handshake step,
     * Section 4.3). Only for a return where the seller owes a contribution
     * (SELLER_FAULT/SHARED); the service re-checks party, ACCEPTED state, and
     * fee-owed. The fee settles out-of-band — this records the figure.
     */
    @PostMapping("/transactions/{id}/return-agree-fee")
    public String agreeReturnFee(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long id,
                                 @RequestParam("returnId") Long returnId,
                                 @RequestParam("fee") BigDecimal fee,
                                 RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            returnService.agreeFee(returnId, seller, fee);
            flash.addFlashAttribute("successMessage",
                    "Return fee recorded for Transaction ID: " + id
                            + ". Transfer it to the buyer, then mark it sent.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller marks the agreed fee transferred to the buyer (second handshake
     * step, Section 4.3), recording the transfer reference. The buyer confirms
     * receipt before they can ship. The service re-checks party, ACCEPTED state,
     * fee-owed, and that a fee was agreed first.
     */
    @PostMapping("/transactions/{id}/return-fee-sent")
    public String markReturnFeeSent(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    @RequestParam("returnId") Long returnId,
                                    @RequestParam("reference") String reference,
                                    RedirectAttributes flash) {
        User seller = principal.getUser();
        try {
            returnService.markFeeSent(returnId, seller, reference);
            flash.addFlashAttribute("successMessage",
                    "Return fee marked as sent for Transaction ID: " + id
                            + ". Waiting for the buyer to confirm they've received it.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller accepts the buyer's proposed return fee (fee-agreement
     * attestation) — locks it as the agreed figure.
     */
    @PostMapping("/transactions/{id}/return-accept-fee")
    public String acceptProposedFee(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    @RequestParam("returnId") Long returnId,
                                    RedirectAttributes flash) {
        try {
            returnService.acceptProposedFee(returnId, principal.getUser());
            flash.addFlashAttribute("successMessage",
                    "Return fee accepted for Transaction ID: " + id
                            + ". It is now locked — transfer it to the buyer, then mark it sent.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller declines the buyer's proposed return fee (doesn't match what was
     * agreed) — reason mandatory; the buyer re-proposes.
     */
    @PostMapping("/transactions/{id}/return-decline-fee")
    public String declineProposedFee(@AuthenticationPrincipal UserPrincipal principal,
                                     @PathVariable Long id,
                                     @RequestParam("returnId") Long returnId,
                                     @RequestParam("note") String note,
                                     RedirectAttributes flash) {
        try {
            returnService.declineProposedFee(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Proposed fee declined for Transaction ID: " + id
                            + ". The buyer has been asked to agree the figure with you and "
                            + "propose it again.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller asks the buyer to cover the return shipping fee (responsibility
     * transfer, alternative flow). One-shot; the buyer's answer is final.
     */
    @PostMapping("/transactions/{id}/return-request-fee-cover")
    public String requestBuyerFeeCover(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       @RequestParam("returnId") Long returnId,
                                       RedirectAttributes flash) {
        try {
            returnService.requestBuyerFeeCover(returnId, principal.getUser());
            flash.addFlashAttribute("successMessage",
                    "Request sent for Transaction ID: " + id
                            + ". The buyer has been asked to accept or decline covering the "
                            + "return shipping fee.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller reports that the buyer hasn't confirmed the return fee (item C, Obs 11
     * follow-on). The mirror of the buyer's fee-stall report: there the buyer
     * reports the seller hasn't SENT the fee; here the seller reports they've sent
     * it but the buyer won't CONFIRM, leaving the return stuck. Lighter mechanism
     * (Option B): it nudges the buyer and flags an admin, but opens no response
     * window and arms no terminal — the success copy makes no ruling promise.
     * Service gates it to a mandated return in ACCEPTED with a seller-owed fee
     * already marked sent, not yet confirmed, and no prior report.
     */
    @PostMapping("/transactions/{id}/return-report-fee-not-confirmed")
    public String reportFeeNotConfirmed(@AuthenticationPrincipal UserPrincipal principal,
                                        @PathVariable Long id,
                                        @RequestParam("returnId") Long returnId,
                                        @RequestParam(value = "note", required = false) String note,
                                        RedirectAttributes flash) {
        try {
            returnService.reportFeeNotConfirmed(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Report submitted for Transaction ID: " + id
                            + ". The buyer has been asked to confirm the return fee, and an admin "
                            + "has been notified.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller uploads an evidence file on a mandated return (proof-upload stage).
     * The evidence PURPOSE is derived server-side by EvidenceService (wrong-item
     * proof while their wrong-item report is live; fee-transfer proof in a
     * contested fee state) — never trusted from the form. Tika-validated, stored
     * on Cloudinary as an authenticated asset; write-once (no delete endpoint).
     */
    @PostMapping("/transactions/{id}/return-evidence")
    public String uploadReturnEvidence(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       @RequestParam("returnId") Long returnId,
                                       @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
                                       @RequestParam(value = "caption", required = false) String caption,
                                       RedirectAttributes flash) {
        try {
            evidenceService.uploadEvidence(returnId, principal.getUser(), file, caption);
            flash.addFlashAttribute("successMessage",
                    "Evidence uploaded for Transaction ID: " + id
                            + ". It is now part of the return's record and visible to the admin "
                            + "reviewing the case.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Seller views one evidence file: authorization checked (party-or-admin,
     * evidence-belongs-to-transaction), then redirect to a freshly generated
     * time-limited Cloudinary link (~10 min). Nothing is persisted; the
     * Cloudinary URL never appears in a template.
     */
    @GetMapping("/transactions/{id}/evidence/{evidenceId}")
    public String viewReturnEvidence(@AuthenticationPrincipal UserPrincipal principal,
                                     @PathVariable Long id,
                                     @PathVariable Long evidenceId,
                                     RedirectAttributes flash) {
        try {
            return "redirect:" + evidenceService.timedViewUrlFor(
                    evidenceId, id, principal.getUser());
        } catch (EntityValidationException | AccessDeniedException | IllegalStateException e) {
            flash.addFlashAttribute("errorMessage",
                    "That evidence file could not be opened.");
            return "redirect:/seller/transactions/" + id;
        }
    }

    /**
     * Seller uploads forward-leg dispute evidence (what was actually sent).
     * Purpose is derived server-side (DISPATCH_CONDITION_PROOF); gate is
     * dispute OPEN/UNDER_REVIEW. Write-once, Cloudinary, Tika-validated.
     */
    @PostMapping("/transactions/{id}/dispute-evidence")
    public String uploadDisputeEvidence(@AuthenticationPrincipal UserPrincipal principal,
                                        @PathVariable Long id,
                                        @RequestParam("disputeId") Long disputeId,
                                        @RequestParam("file") org.springframework.web.multipart.MultipartFile file,
                                        @RequestParam(value = "caption", required = false) String caption,
                                        RedirectAttributes flash) {
        try {
            evidenceService.uploadDisputeEvidence(disputeId, principal.getUser(), file, caption);
            flash.addFlashAttribute("successMessage",
                    "Evidence uploaded for Transaction ID: " + id
                            + ". It is now part of the dispute's record and visible to the admin "
                            + "reviewing the case.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/seller/transactions/" + id;
    }

    /**
     * Builds the dispute/return overlay badge map (obs 2/3) for a user's
     * dashboard in two batch queries — txId → BadgeOverlay. Mirrors the buyer
     * dashboard; the booleans use the same shared status sets, so a row badges
     * identically here, on the buyer dashboard, and on either detail page.
     */
    private java.util.Map<Long, com.alarina.web.TransactionBadgeHelper.BadgeOverlay> buildOverlayMap(User user) {
        java.util.Set<Long> disputedIds = disputeService.transactionIdsWithActiveDispute(user);
        java.util.Set<Long> awaitingReturnIds = returnService.transactionIdsAwaitingReturn(user);
        java.util.Map<Long, com.alarina.web.TransactionBadgeHelper.BadgeOverlay> map = new java.util.HashMap<>();
        java.util.Set<Long> allIds = new java.util.HashSet<>(disputedIds);
        allIds.addAll(awaitingReturnIds);
        for (Long txId : allIds) {
            com.alarina.web.TransactionBadgeHelper.BadgeOverlay overlay = txBadge.overlay(
                    disputedIds.contains(txId), awaitingReturnIds.contains(txId));
            if (overlay != null) {
                map.put(txId, overlay);
            }
        }
        return map;
    }

    private static boolean isActive(TransactionStatus s) {
        return s != TransactionStatus.COMPLETED
                && s != TransactionStatus.CANCELLED
                && s != TransactionStatus.REJECTED
                && s != TransactionStatus.REFUNDED;
    }

    /**
     * When the seller may raise a dispute. The seller's only legitimate grounds
     * are: PAID — before the item ships (e.g. after a rejected cancellation
     * request); or DISPATCHED once the delivery deadline has passed — the buyer
     * is sitting on a shipped item without confirming receipt. The seller gets
     * NO dispute path once the buyer has the item: there is nothing for the
     * seller to dispute, and if the buyer goes quiet the auto-release pays the
     * seller anyway. (Confirming receipt moves the transaction to COMPLETED,
     * which nobody can dispute.)
     */
    private static boolean sellerMayRaiseDispute(Transaction tx) {
        TransactionStatus s = tx.getStatus();
        if (s == TransactionStatus.PAID) {
            return true;   // unchanged — the seller may always dispute a funded, pre-dispatch deal
        }
        if (s == TransactionStatus.DISPATCHED) {
            DeliveryMode mode = tx.getDeliveryMode();
            // Warned modes (courier + local-dispatch): the seller's option opens exactly
            // when the grace-expiry warning fires. This mirrors the DisputeService gate
            // (warned mode + DISPATCHED + graceExpiryWarnedAt != null) so the button and
            // the service guard cannot drift — a seller never sees a button the service
            // would refuse.
            if (mode == DeliveryMode.STANDARD_COURIER || mode == DeliveryMode.LOCAL_DISPATCH) {
                return tx.getGraceExpiryWarnedAt() != null;
            }
            // PICKUP has no grace warning; keep the pre-existing deadline rule.
            // Documented mismatch (safe direction, intentionally not changed): the
            // service is more permissive for PICKUP pre-deadline — its Stage-4 gate
            // never gates PICKUP at all — but the button stays deadline-gated here,
            // matching long-standing web behaviour. Changing it would flip a Stage 4
            // test (createDispute_pickupSeller_beforeWarning_succeeds).
            return tx.getDeliveryDeadline() != null
                    && tx.getDeliveryDeadline().isBefore(LocalDate.now(WAT));
        }
        // DELIVERED and any other state: the seller's raise button stays hidden.
        // Documented mismatch (safe direction, intentionally not changed): the service
        // treats DELIVERED as disputable, but on the web the buyer's inspection-return
        // is the path in that state, so the seller's raise button is not offered.
        return false;
    }
}