package com.alarina.controller;

import com.alarina.controller.dto.CreateTransactionRequest;
import com.alarina.controller.dto.SellerSearchRequest;
import com.alarina.controller.dto.SellerSearchResponse;
import com.alarina.controller.dto.SendInviteRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.CancellationRequest;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.*;
import com.alarina.repository.UserRepository;
import com.alarina.web.TransactionBadgeHelper;
import com.alarina.security.UserPrincipal;
import com.alarina.service.CancellationService;
import com.alarina.service.DisputeService;
import com.alarina.service.EscrowEngineService;
import com.alarina.service.InviteService;
import com.alarina.service.ReturnService;
import com.alarina.service.TransactionFeeService;
import com.alarina.service.TransactionService;
import com.alarina.service.SellerSearchLimitService;
import com.alarina.service.UserIdentifierResolver;
import com.alarina.security.BucketProvider;
import com.alarina.util.PhoneNumberCanonicalizer;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * Browser-facing buyer console: dashboard, transaction creation, the
 * read-only detail page, and the buyer-side lifecycle actions
 * (cancel a pending request, fund the escrow once accepted).
 *
 * Authorization is enforced at two layers: WebSecurityConfig maps
 * /buyer/** to hasRole('BUYER'), and this class is @PreAuthorize-gated.
 */
@Controller
@RequestMapping("/buyer")
@PreAuthorize("hasRole('BUYER')")
public class BuyerController {

    private final TransactionService transactionService;
    private final UserRepository userRepository;
    private final TransactionFeeService feeService;
    private final EscrowEngineService escrowEngineService;
    private final com.alarina.repository.DeliveryConfirmationRepository deliveryConfirmationRepository;
    private final com.alarina.service.NotificationService notificationService;
    private final DisputeService disputeService;
    private final CancellationService cancellationService;
    private final ReturnService returnService;
    private final com.alarina.service.EvidenceService evidenceService;
    private final com.alarina.web.TransactionBadgeHelper txBadge;
    private final com.alarina.service.RatingService ratingService;
    private final com.alarina.service.FraudReportService fraudReportService;
    private final InviteService inviteService;
    private final SellerSearchLimitService sellerSearchLimitService;
    private final BucketProvider bucketProvider;
    private final UserIdentifierResolver userIdentifierResolver;

    public BuyerController(TransactionService transactionService,
                           UserRepository userRepository,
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
                           com.alarina.service.NotificationService notificationService,
                           InviteService inviteService,
                           SellerSearchLimitService sellerSearchLimitService,
                           BucketProvider bucketProvider,
                           UserIdentifierResolver userIdentifierResolver) {
        this.transactionService = transactionService;
        this.userRepository = userRepository;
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
        this.notificationService = notificationService;
        this.inviteService = inviteService;
        this.sellerSearchLimitService = sellerSearchLimitService;
        this.bucketProvider = bucketProvider;
        this.userIdentifierResolver = userIdentifierResolver;
    }

    /**
     * Seller-by-identifier search (the app's one JSON endpoint). A verified buyer
     * types a seller's exact email or phone; on an eligible match this returns the
     * seller's name and rating for the confirm modal. Exact-match only — never a
     * partial/enumerable list — and rate-limited two ways: a 10/hour ceiling and a
     * 10-wrong-attempt -> 24h lockout. Always HTTP 200; the response status field
     * carries the outcome (found / not_found / invalid / rate_limited / blocked),
     * so the browser has exactly one response shape to handle. (The class is
     * already @PreAuthorize hasRole('BUYER'); no method-level gate is needed.)
     *
     * <p>Check order is deliberate: (1) if the buyer is inside the 24h block,
     * return blocked WITHOUT consuming a ceiling token or resolving; (2) take a
     * ceiling token, return rate_limited if exhausted; (3) validate shape here
     * (not @Valid, which would 400 and break the single-shape contract) — blank,
     * oversize, or not-an-email-or-phone is a typo: invalid, no strike, no lookup;
     * (4) resolve — a hit records success and returns name+rating, a well-formed
     * miss records a wrong attempt and maps its outcome.
     */
    @PostMapping("/transactions/seller-search")
    @ResponseBody
    public SellerSearchResponse sellerSearch(
            @AuthenticationPrincipal UserPrincipal principal,
            @RequestBody SellerSearchRequest request) {

        User buyer = principal.getUser();
        if (buyer.getKycStatus() != KycStatus.VERIFIED) {
            return SellerSearchResponse.blocked(
                    "Complete KYC verification before searching for a seller.");
        }

        // (1) 24h wrong-attempt lockout — before anything else, so a blocked
        // buyer neither burns a ceiling token nor triggers a lookup.
        if (sellerSearchLimitService.isBlocked(buyer)) {
            return SellerSearchResponse.blocked(sellerSearchBlockedMessage());
        }

        // (2) 10/hour ceiling.
        if (!bucketProvider.resolveSellerSearchBucket(buyer.getId()).tryConsume(1)) {
            return SellerSearchResponse.rateLimited();
        }

        // (3) Shape gate (explicit, not @Valid — keeps the always-200 contract).
        // Blank, oversize, or not-an-email-or-phone is a typo: no strike, no
        // lookup. Null-safe against a JSON body with a missing/null identifier.
        String raw = request == null ? null : request.identifier();
        String identifier = raw == null ? "" : raw.trim();
        if (identifier.isEmpty() || identifier.length() > 100
                || !looksLikeEmailOrPhone(identifier)) {
            return SellerSearchResponse.invalid();
        }

        // (4) Resolve to an eligible seller (same predicate create enforces).
        User seller = userIdentifierResolver.resolveVerifiedSellerOrNull(identifier);
        if (seller != null) {
            sellerSearchLimitService.recordSuccess(buyer);
            return SellerSearchResponse.found(
                    seller.getFullName(), ratingService.averageFor(seller.getId()));
        }

        // Well-formed but no eligible seller — a wrong attempt.
        SellerSearchLimitService.Outcome outcome =
                sellerSearchLimitService.recordWrongAttempt(buyer);
        return switch (outcome) {
            case BLOCKED -> SellerSearchResponse.blocked(sellerSearchBlockedMessage());
            case WARNING -> SellerSearchResponse.notFound(
                    "No seller found with that email or phone. One search attempt left before "
                            + "a 24-hour pause — double-check the exact details, or send a "
                            + "transaction invite instead.");
            case COUNTED -> SellerSearchResponse.notFound(null);
        };
    }

    /** True if the identifier is a plausible email or Nigerian phone shape. */
    private boolean looksLikeEmailOrPhone(String identifier) {
        if (identifier.contains("@")) {
            return identifier.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
        }
        return PhoneNumberCanonicalizer.tryCanonicalize(identifier) != null;
    }

    /** The buyer-facing 24h-block message. */
    private String sellerSearchBlockedMessage() {
        return "Too many searches didn't match a seller, so seller search is paused for "
                + "24 hours for security. Double-check the exact email or phone your seller "
                + "registered with, or send them a transaction invite instead.";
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

        List<Transaction> transactions = transactionService.findForUser(buyer).stream()
                .sorted(Comparator.comparing(Transaction::getCreatedAt).reversed())
                .toList();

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
        model.addAttribute("user", buyer);
        model.addAttribute("transactions", transactions);
        model.addAttribute("totalCount", transactions.size());
        model.addAttribute("activeCount", activeCount);
        model.addAttribute("completedCount", completedCount);
        model.addAttribute("refundedCount", refundedCount);
        model.addAttribute("cancelledCount", cancelledCount);
        model.addAttribute("rejectedCount", rejectedCount);
        model.addAttribute("overlayMap", buildOverlayMap(buyer));
        return "buyer/dashboard";
    }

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
        return "buyer/transaction-new";
    }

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
            return "buyer/transaction-new";
        }

        try {
            Transaction created = transactionService.createTransaction(buyer, request);
            flash.addFlashAttribute("successMessage",
                    "Transaction ID: " + created.getId() + " created and sent to "
                            + created.getSeller().getFullName() + " for acceptance.");
            return "redirect:/buyer/dashboard";
        } catch (EntityValidationException e) {
            model.addAttribute("user", buyer);
            if (e.getField() != null) {
                // The service named the field this rule concerns, so the message
                // is shown under that input rather than as a page-level banner.
                // The rule itself stays defined once, in the service.
                bindingResult.rejectValue(e.getField(), "invalid", e.getMessage());
            } else {
                model.addAttribute("errorMessage", e.getMessage());
            }
            return "buyer/transaction-new";
        } catch (InvalidStateException e) {
            model.addAttribute("user", buyer);
            model.addAttribute("errorMessage", e.getMessage());
            return "buyer/transaction-new";
        }
    }

    // ── Transaction invites (send side) ───────────────────────────────────

    /**
     * Show the send-invite form. A buyer invites a specific person (by email or
     * phone) into a transaction they define here; when the recipient accepts,
     * the real transaction is created with both parties bound. KYC-gated, like
     * creating a transaction directly.
     */
    @GetMapping("/invites/send")
    public String sendInviteForm(@AuthenticationPrincipal UserPrincipal principal,
                                 RedirectAttributes flash,
                                 Model model) {
        User buyer = principal.getUser();

        if (buyer.getKycStatus() != KycStatus.VERIFIED) {
            flash.addFlashAttribute("errorMessage",
                    "You must complete KYC verification before sending a transaction invite.");
            return "redirect:/buyer/dashboard";
        }

        model.addAttribute("user", buyer);
        model.addAttribute("request", emptySendInviteRequest());
        return "buyer/invite-send";
    }

    /**
     * Submit the send-invite form. Validates the full deal (bean validation),
     * then delegates to InviteService.sendInPlatformInvite, which enforces the
     * buyer-only rule, the mode-conditional pickup/address rules (surfaced under
     * the relevant field, like transaction creation), generates the token, and
     * links the recipient if they already have an account. On success the buyer
     * is taken to their sent-invites list, where the shareable link is shown.
     */
    @PostMapping("/invites/send")
    public String sendInvite(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @ModelAttribute("request") SendInviteRequest request,
            BindingResult bindingResult,
            RedirectAttributes flash,
            Model model) {

        User buyer = principal.getUser();

        if (buyer.getKycStatus() != KycStatus.VERIFIED) {
            flash.addFlashAttribute("errorMessage",
                    "You must complete KYC verification before sending a transaction invite.");
            return "redirect:/buyer/dashboard";
        }

        if (bindingResult.hasErrors()) {
            model.addAttribute("user", buyer);
            return "buyer/invite-send";
        }

        try {
            inviteService.sendInPlatformInvite(buyer, request);
            flash.addFlashAttribute("successMessage",
                    "Invite created. Share the link below with the person you want to "
                            + "transact with — it's on your sent-invites list.");
            return "redirect:/buyer/invites";
        } catch (EntityValidationException e) {
            model.addAttribute("user", buyer);
            if (e.getField() != null) {
                // Field-specific rule (e.g. the mode-conditional address/pickup
                // rules from the service): show it under that input, matching the
                // create-transaction flow. The rule stays defined once, in the service.
                bindingResult.rejectValue(e.getField(), "invalid", e.getMessage());
            } else {
                model.addAttribute("errorMessage", e.getMessage());
            }
            return "buyer/invite-send";
        } catch (InvalidStateException e) {
            model.addAttribute("user", buyer);
            model.addAttribute("errorMessage", e.getMessage());
            return "buyer/invite-send";
        }
    }

    /**
     * The buyer's sent transaction invites, newest first, each with its
     * shareable link (built by InviteService from the token). This is where the
     * buyer copies the link to send after creating an invite.
     */
    @GetMapping("/invites")
    public String sentInvites(@AuthenticationPrincipal UserPrincipal principal,
                              Model model) {
        User buyer = principal.getUser();
        List<com.alarina.model.entity.TransactionInvite> invites =
                inviteService.listSentBy(buyer);

        // invite id → shareable URL, passed alongside the list (same pattern as
        // buildOverlayMap for the dashboard) so the template does no URL assembly.
        java.util.Map<Long, String> inviteUrls = new java.util.HashMap<>();
        for (com.alarina.model.entity.TransactionInvite inv : invites) {
            if (inv.getToken() != null) {
                inviteUrls.put(inv.getId(), inviteService.inviteUrl(inv.getToken()));
            }
        }

        model.addAttribute("user", buyer);
        model.addAttribute("invites", invites);
        model.addAttribute("inviteUrls", inviteUrls);
        return "buyer/invites-sent";
    }

    /**
     * Hide a settled sent invite from the list (soft delete). The service
     * enforces ownership and the settled-state rule (including flipping an
     * aged pending invite to expired before hiding); a guard failure surfaces
     * as a flash.
     */
    @PostMapping("/invites/{id}/hide")
    public String hideSentInvite(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long id,
                                 RedirectAttributes flash) {
        try {
            inviteService.hideSentInvite(id, principal.getUser());
            flash.addFlashAttribute("successMessage", "Invite hidden from your list.");
        } catch (EntityValidationException | InvalidStateException
                 | org.springframework.security.access.AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/invites";
    }

    @GetMapping("/transactions/{id}")
    public String transactionDetail(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    RedirectAttributes flash,
                                    Model model) {
        User buyer = principal.getUser();
        try {
            Transaction tx = transactionService.findById(id, buyer);
            BigDecimal buyerFee = feeService.calculateBuyerFee(tx.getAgreedAmount());
            model.addAttribute("user", buyer);
            model.addAttribute("tx", tx);
            model.addAttribute("buyerFee", buyerFee);
            model.addAttribute("buyerTotal", tx.getAgreedAmount().add(buyerFee));

            // Dispute context for the inline dispute card. A dispute that is
            // OPEN or UNDER_REVIEW is "active": it suppresses confirm-receipt
            // and the raise form. A RESOLVED/CLOSED dispute renders read-only.
            Optional<Dispute> latestDispute = disputeService.latestDisputeForTransaction(tx);
            boolean disputeActive = latestDispute
                    .map(d -> d.getStatus() == DisputeStatus.OPEN
                            || d.getStatus() == DisputeStatus.UNDER_REVIEW
                            || d.getStatus() == DisputeStatus.DEFERRED)
                    .orElse(false);
            model.addAttribute("dispute", latestDispute.orElse(null));
            model.addAttribute("disputeActive", disputeActive);
            model.addAttribute("disputeMessages",
                    latestDispute.map(disputeService::messagesForDispute).orElse(List.of()));

            // Proof-upload (forward leg): evidence on the dispute (empty when none).
            model.addAttribute("disputeEvidenceFiles",
                    latestDispute.map(d -> evidenceService.listForDispute(d.getId()))
                            .orElse(List.of()));

            // obs 2/3: the status-badge overlay, computed from the SAME predicates
            // the dashboard uses so a row badges identically on both surfaces.
            // disputed = an active dispute EXISTS (not "the latest is active") —
            // the any-active question the dashboard's batch query asks. Return is
            // checked against the in-progress set, not returnRequest != null (which
            // would wrongly fire for a COMPLETED return).
            boolean overlayDisputed = disputeService.activeDisputeForTransaction(tx).isPresent();


            // Confirm Receipt is blocked only when the BUYER's own dispute is
            // OPEN or UNDER_REVIEW. A seller-raised dispute leaves it available
            // (confirming resolves it in the seller's favour); a DEFERRED hold —
            // even on a buyer-raised dispute — also leaves it available, because
            // the hold exists for the item to arrive and confirming closes the
            // dispute in the seller's favour.
            boolean buyerRaisedBlocking = latestDispute
                    .map(d -> d.getRaisedBy().getId().equals(buyer.getId())
                            && (d.getStatus() == DisputeStatus.OPEN
                            || d.getStatus() == DisputeStatus.UNDER_REVIEW))
                    .orElse(false);
            model.addAttribute("buyerConfirmBlocked", buyerRaisedBlocking);

            // Mutual-cancellation context. A PENDING request freezes the
            // transaction; the viewer either responds to it (if the other
            // party raised it) or withdraws it (if they did). canRequestCancel
            // drives the "Request cancellation" button.
            Optional<CancellationRequest> pendingCancel =
                    cancellationService.findPendingForTransaction(tx);
            boolean cancelRequestByMe = pendingCancel
                    .map(r -> r.getRequester().getId().equals(buyer.getId()))
                    .orElse(false);
            model.addAttribute("cancelRequest", pendingCancel.orElse(null));
            model.addAttribute("cancelRequestPending", pendingCancel.isPresent());
            model.addAttribute("cancelRequestByMe", cancelRequestByMe);
            model.addAttribute("canRequestCancel",
                    cancellationService.canRequestCancellation(tx, buyer));
            model.addAttribute("declinedCancelRequest",
                    cancellationService.latestDeclinedRequestByRequester(tx, buyer).orElse(null));

            // Return context for the inline return card (Section 4.2). The latest
            // return on this tx (any status) drives a state-based card; the flag
            // marks a dispute-mandated return, and the logistics carry carrier
            // details for the shipped/received states.
            Optional<ReturnService.ReturnSummary> returnSummary =
                    returnService.latestReturnForTransaction(tx);
            model.addAttribute("returnRequest",
                    returnSummary.map(ReturnService.ReturnSummary::request).orElse(null));
            model.addAttribute("returnFromDispute",
                    returnSummary.map(ReturnService.ReturnSummary::fromDispute).orElse(false));
            model.addAttribute("returnLogistics",
                    returnSummary.map(ReturnService.ReturnSummary::logistics).orElse(null));
            model.addAttribute("returnFeeOwed",
                    returnSummary.map(ReturnService.ReturnSummary::feeOwed).orElse(false));

            // Countdown/banner data (Stage 6) — one shared computation used by both
            // the buyer and seller detail pages, so the countdowns can't diverge.
            model.addAttribute("countdown", escrowEngineService.countdownFor(tx));

            // Proof-upload: evidence on the return (empty list when none). The
            // uploader is join-fetched so the template can name them.
            model.addAttribute("evidenceFiles",
                    returnSummary.map(s -> evidenceService.listForReturn(s.request().getId()))
                            .orElse(List.of()));

            // obs 2/3: complete the overlay — return leg uses the in-progress set.
            boolean overlayAwaitingReturn = returnSummary
                    .map(s -> ReturnService.IN_PROGRESS_RETURN_STATUSES.contains(
                            s.request().getStatus()))
                    .orElse(false);
            model.addAttribute("badgeOverlay",
                    txBadge.overlay(overlayDisputed, overlayAwaitingReturn));

            // obs 4: hide Confirm Receipt in two cases the buyerConfirmBlocked
            // flag misses, both leaving the tx DISPATCHED while confirm-receipt is
            // meaningless. (part 1) a return is pending — a FAVOUR_BUYER + return
            // resolution → dispute RESOLVED (not blocking) but escrow flips only on
            // return-confirm, so the card would otherwise show; a return existing
            // means the item is going back, nothing to receive (independent of the
            // dispute reason). (part 2) a buyer-raised dispute on a DELIVERY HOLD
            // whose reason implies the item arrived (obs 9): the hold exists for an
            // item to arrive (obs-13), so NOT_DELIVERED keeps confirm available, but
            // a delivered-* reason means it's already in hand — hide it even on hold.
            boolean returnPending = returnSummary.isPresent();
            boolean deliveredDisputeOnHold = latestDispute
                    .map(d -> d.getStatus() == DisputeStatus.DEFERRED
                            && d.getRaisedBy().getId().equals(buyer.getId())
                            && d.getReasonType() != null
                            && d.getReasonType().impliesDelivered())
                    .orElse(false);
            model.addAttribute("confirmReceiptHidden", returnPending || deliveredDisputeOnHold);

            // Forward delivery-code lock state (LOCAL_DISPATCH): expose whether the
            // buyer's code is locked and whether an unlock request is already open,
            // so the confirm-receipt card can morph to a request-unlock control.
            boolean codeLocked = false;
            boolean unlockRequested = false;
            // The DeliveryConfirmation for this transaction (LOCAL_DISPATCH), exposed
            // to the template so the identity-code card can read confirmation.identityCode.
            // Null for non-LOCAL_DISPATCH or when no confirmation row exists yet.
            com.alarina.model.entity.DeliveryConfirmation confirmationForView = null;
            if (tx.getDeliveryMode().name().equals("LOCAL_DISPATCH")) {
                java.util.Optional<com.alarina.model.entity.DeliveryConfirmation> dcOpt =
                        deliveryConfirmationRepository.findByTransactionId(id);
                if (dcOpt.isPresent()) {
                    com.alarina.model.entity.DeliveryConfirmation dc = dcOpt.get();
                    confirmationForView = dc;
                    codeLocked = dc.getFailedAttempts()
                            >= com.alarina.config.EscrowConstants.MAX_WRONG_CODE_ATTEMPTS;
                    unlockRequested = Boolean.TRUE.equals(dc.getUnlockRequested());
                }
            }
            model.addAttribute("codeLocked", codeLocked);
            model.addAttribute("unlockRequested", unlockRequested);
            model.addAttribute("confirmation", confirmationForView);

            // Stage 2c: the active delivery hold (if any) for the both-party hold
            // notice in the IN_TRANSIT return branch. Null when no hold is active.
            // Mirrors the seller-side passthrough.
            java.time.Instant returnHoldUntil = returnSummary
                    .map(ReturnService.ReturnSummary::request)
                    .map(com.alarina.model.entity.ReturnRequest::getReturnHoldUntil)
                    .orElse(null);
            model.addAttribute("returnHoldUntil", returnHoldUntil);

            // Obs 11 follow-on (15-min grace gate): the instant the buyer becomes
            // eligible to report seller-never-accepted (= return createdAt + grace),
            // and whether that has elapsed. Both the gated report button and the
            // pre-report countdown read these — the template does no time math, and
            // the service enforces the same threshold independently. Only meaningful
            // for a REQUESTED return; null/false otherwise so it can't surface in
            // other states. Mirrors the seller passthrough.
            java.time.Instant reportEligibleAt = returnSummary
                    .map(ReturnService.ReturnSummary::request)
                    .filter(r -> r.getStatus() == com.alarina.model.enums.ReturnStatus.REQUESTED)
                    .map(r -> r.getCreatedAt().plus(java.time.Duration.ofMinutes(
                            com.alarina.config.EscrowConstants.RETURN_REPORT_GRACE_MINUTES)))
                    .orElse(null);
            model.addAttribute("reportEligibleAt", reportEligibleAt);
            model.addAttribute("reportGraceElapsed",
                    reportEligibleAt != null && !java.time.Instant.now().isBefore(reportEligibleAt));

            // Bilateral rating: whether this buyer may rate now (a party, tx
            // COMPLETED/REFUNDED, not already rated), the ratings already on this
            // tx (to show "you rated N stars" once done), and each party's average
            // score for the inline star beside their name (placement b).
            model.addAttribute("canRate", ratingService.canRate(id, buyer));
            model.addAttribute("txRatings", ratingService.ratingsForTransaction(id));
            model.addAttribute("buyerAvgScore", ratingService.averageFor(tx.getBuyer().getId()));

            // Fraud reporting: whether this buyer may still report the other
            // party on this transaction, and their own report if they filed one
            // (so the page shows its status instead of the link).
            model.addAttribute("canReport", fraudReportService.canReport(id, buyer));
            model.addAttribute("myFraudReport",
                    fraudReportService.myReportFor(id, buyer).orElse(null));
            model.addAttribute("sellerAvgScore", ratingService.averageFor(tx.getSeller().getId()));

            return "buyer/transaction-detail";
        } catch (EntityValidationException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", "That transaction could not be found.");
            return "redirect:/buyer/dashboard";
        }
    }

    @PostMapping("/transactions/{id}/cancel")
    public String cancelTransaction(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    @RequestParam(value = "reason", required = false) String reason,
                                    RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            transactionService.cancelTransaction(id, buyer, reason);
            flash.addFlashAttribute("successMessage", "Transaction ID: " + id + " has been cancelled.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer requests a mutual cancellation of a funded (PAID) transaction. The
     * seller accepts (full refund + CANCELLED) or declines (the buyer's
     * remaining lever is a dispute).
     */
    @PostMapping("/transactions/{id}/cancel-request")
    public String requestCancellation(@AuthenticationPrincipal UserPrincipal principal,
                                      @PathVariable Long id,
                                      @RequestParam(value = "reason", required = false) String reason,
                                      RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            cancellationService.requestCancellation(id, buyer, reason);
            flash.addFlashAttribute("successMessage",
                    "Cancellation requested for Transaction ID: " + id
                            + ". The seller has been notified to accept or decline.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /** Buyer accepts the seller's cancellation request → full refund + CANCELLED. */
    @PostMapping("/transactions/{id}/cancel-accept")
    public String acceptCancellation(@AuthenticationPrincipal UserPrincipal principal,
                                     @PathVariable Long id,
                                     RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            cancellationService.acceptCancellation(id, buyer);
            flash.addFlashAttribute("successMessage",
                    "Cancellation accepted for Transaction ID: " + id
                            + ". You have been refunded in full.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /** Buyer declines the seller's cancellation request. */
    @PostMapping("/transactions/{id}/cancel-decline")
    public String declineCancellation(@AuthenticationPrincipal UserPrincipal principal,
                                      @PathVariable Long id,
                                      @RequestParam(value = "reason", required = false) String reason,
                                      RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            cancellationService.declineCancellation(id, buyer, reason);
            flash.addFlashAttribute("successMessage",
                    "Cancellation request declined for Transaction ID: " + id + ".");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /** Buyer withdraws their own pending cancellation request. */
    @PostMapping("/transactions/{id}/cancel-withdraw")
    public String withdrawCancellation(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            cancellationService.withdrawCancellation(id, buyer);
            flash.addFlashAttribute("successMessage",
                    "Your cancellation request for Transaction ID: " + id + " has been withdrawn.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer records consent to Local Dispatch (S3.1b). Delegates to the
     * TransactionService, which gates on LOCAL_DISPATCH + (ACCEPTED|PAID)
     * and performs the atomic both-parties flip. Restored after being
     * dropped from the S3.4 full-file rewrite.
     */
    @PostMapping("/transactions/{id}/consent")
    public String consentLocalDispatch(@AuthenticationPrincipal UserPrincipal principal,
                                       @PathVariable Long id,
                                       RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            transactionService.recordBuyerDispatchConsent(id, buyer);
            flash.addFlashAttribute("successMessage",
                    "You have consented to Local Dispatch for Transaction ID: " + id + "." + "You can now fund the escrow to proceed with the transaction.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer initiates payment for an ACCEPTED transaction. Delegates to
     * EscrowEngineService.initiatePayment, which gates (party, ACCEPTED,
     * LOCAL_DISPATCH consent), creates a PENDING Payment, and returns the
     * Paystack hosted-checkout URL. We redirect the browser there; nothing is
     * funded yet - escrow/PAID happen when the webhook/callback confirms the
     * charge. A gateway failure (PaymentGatewayException) surfaces as an error.
     */
    @PostMapping("/transactions/{id}/fund")
    public String fundEscrow(@AuthenticationPrincipal UserPrincipal principal,
                             @PathVariable Long id,
                             RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            String checkoutUrl = escrowEngineService.initiatePayment(id, buyer);
            return "redirect:" + checkoutUrl;
        } catch (com.alarina.exception.PaymentGatewayException e) {
            flash.addFlashAttribute("errorMessage",
                    "We couldn't start the payment just now. Please try again in a moment.");
            return "redirect:/buyer/transactions/" + id;
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
            return "redirect:/buyer/transactions/" + id;
        }
    }


    /**
     * Buyer confirms receipt (DISPATCHED → DELIVERED → COMPLETED). For
     * LOCAL_DISPATCH the delivery code is required and verified by the
     * service; for other modes it is absent. On success the escrow is
     * released to the seller and the transaction completes.
     */
    @PostMapping("/transactions/{id}/confirm-receipt")
    public String confirmReceipt(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long id,
                                 @RequestParam(value = "deliveryCode", required = false) String deliveryCode,
                                 HttpServletRequest request,
                                 RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            escrowEngineService.confirmReceipt(id, buyer, deliveryCode, request.getRemoteAddr());
            flash.addFlashAttribute("successMessage",
                    "Receipt confirmed for Transaction ID: " + id
                            + ". Your inspection window has now started — you can inspect the item and, "
                            + "if there is a problem, request a return. The seller's funds stay held "
                            + "until the inspection window ends.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer requests an admin unlock of a locked LOCAL_DISPATCH delivery code.
     * Three server-side guards: party (the tx must be this buyer's, enforced by
     * findById), locked-state (the code must actually be locked), and
     * not-already-requested (one open request per lock). The disabled button is
     * a convenience, never the guard - a curl re-tap is rejected here.
     */
    @PostMapping("/transactions/{id}/request-unlock")
    public String requestUnlock(@AuthenticationPrincipal UserPrincipal principal,
                                @PathVariable Long id, RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            Transaction tx = transactionService.findById(id, buyer);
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
                        "Delivery code unlock requested",
                        "Buyer " + buyer.getFullName() + " is locked out of the delivery code "
                                + "on Transaction ID: " + id + " and has requested an unlock.");
            }
            flash.addFlashAttribute("successMessage",
                    "Unlock request sent. An admin will review it shortly.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer raises a dispute against the transaction. Permitted in the
     * disputable states (PAID through COMPLETED/REFUNDED); the service
     * verifies party membership and blocks a second active dispute. The
     * counterparty is notified and an admin reviews.
     */
    @PostMapping("/transactions/{id}/dispute")
    public String raiseDispute(@AuthenticationPrincipal UserPrincipal principal,
                               @PathVariable Long id,
                               @RequestParam("reason") String reason,
                               @RequestParam("reasonType") String reasonType,
                               RedirectAttributes flash) {
        User buyer = principal.getUser();
        if (reason == null || reason.isBlank()) {
            flash.addFlashAttribute("errorMessage",
                    "Please describe the problem before raising a dispute.");
            return "redirect:/buyer/transactions/" + id;
        }
        // obs 9: the buyer must pick a structured category — it drives Confirm-
        // Receipt visibility (obs 4). Parse it defensively; a missing/garbage
        // value is a malformed submission (the form's select is required).
        DisputeReasonType parsedReasonType;
        if (reasonType == null || reasonType.isBlank()) {
            flash.addFlashAttribute("errorMessage",
                    "Please choose what went wrong before raising a dispute.");
            return "redirect:/buyer/transactions/" + id;
        }
        try {
            parsedReasonType = DisputeReasonType.valueOf(reasonType.trim());
        } catch (IllegalArgumentException e) {
            flash.addFlashAttribute("errorMessage",
                    "Please choose a valid problem type.");
            return "redirect:/buyer/transactions/" + id;
        }
        try {
            disputeService.createDispute(id, buyer, reason.trim(), parsedReasonType);
            flash.addFlashAttribute("successMessage",
                    "Dispute raised for Transaction ID: " + id
                            + ". The other party has been notified and an admin will review it.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer requests a return/refund during the inspection window. Same shape as
     * raiseDispute above — reason + structured category, no file (evidence
     * attaches afterward via the dispute-evidence endpoint once the request
     * exists) — but it routes through raiseInspectionReturn, which enforces the
     * inspection-window guards (buyer-only, DELIVERED and still within the window,
     * NOT_DELIVERED rejected). The reason type is one of the delivered-but-...
     * categories; the form omits "not delivered" and the service refuses it.
     */
    @PostMapping("/transactions/{id}/request-return")
    public String requestReturn(@AuthenticationPrincipal UserPrincipal principal,
                                @PathVariable Long id,
                                @RequestParam("reason") String reason,
                                @RequestParam("reasonType") String reasonType,
                                RedirectAttributes flash) {
        User buyer = principal.getUser();
        if (reason == null || reason.isBlank()) {
            flash.addFlashAttribute("errorMessage",
                    "Please describe the problem with the item before requesting a return.");
            return "redirect:/buyer/transactions/" + id;
        }
        if (reasonType == null || reasonType.isBlank()) {
            flash.addFlashAttribute("errorMessage",
                    "Please choose what's wrong with the item before requesting a return.");
            return "redirect:/buyer/transactions/" + id;
        }
        DisputeReasonType parsedReasonType;
        try {
            parsedReasonType = DisputeReasonType.valueOf(reasonType.trim());
        } catch (IllegalArgumentException e) {
            flash.addFlashAttribute("errorMessage",
                    "Please choose a valid problem type.");
            return "redirect:/buyer/transactions/" + id;
        }
        try {
            disputeService.raiseInspectionReturn(id, buyer, reason.trim(), parsedReasonType);
            flash.addFlashAttribute("successMessage",
                    "Your return request has been submitted for Transaction ID: " + id
                            + ". The seller has been notified and an admin will review it. "
                            + "Your funds stay held while it's reviewed.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer responds to a dispute the seller raised, giving their side so the
     * admin hears both. Only the non-raising party, only while the dispute is
     * active; not gated by delivery timing. The service enforces the rules.
     */
    @PostMapping("/transactions/{id}/dispute-respond")
    public String respondToDispute(@AuthenticationPrincipal UserPrincipal principal,
                                   @PathVariable Long id,
                                   @RequestParam("response") String response,
                                   RedirectAttributes flash) {
        User buyer = principal.getUser();
        if (response == null || response.isBlank()) {
            flash.addFlashAttribute("errorMessage", "Please write your response before submitting.");
            return "redirect:/buyer/transactions/" + id;
        }
        try {
            disputeService.respondToDispute(id, buyer, response);
            flash.addFlashAttribute("successMessage",
                    "Your response has been added to the dispute for Transaction ID: " + id
                            + ". An admin will review both sides.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer adds a message to the active dispute's thread (obs 14). Either party
     * can post while the dispute is active; messages accumulate so the admin sees
     * the full history. The service enforces party membership and an active dispute.
     */
    @PostMapping("/transactions/{id}/dispute-message")
    public String addDisputeMessage(@AuthenticationPrincipal UserPrincipal principal,
                                    @PathVariable Long id,
                                    @RequestParam("message") String message,
                                    RedirectAttributes flash) {
        User buyer = principal.getUser();
        if (message == null || message.isBlank()) {
            flash.addFlashAttribute("errorMessage", "Please write a message before submitting.");
            return "redirect:/buyer/transactions/" + id;
        }
        try {
            disputeService.addMessage(id, buyer, message);
            flash.addFlashAttribute("successMessage",
                    "Your message has been added to the dispute for Transaction ID: " + id + ".");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer acknowledges a dispute the seller raised — "I have no further
     * response, proceed to resolution" (obs 19). Clears the response gate so an
     * admin can resolve without waiting out the window. The service guards it to
     * the counterparty and handles an already-responded click idempotently.
     */
    @PostMapping("/transactions/{id}/dispute-acknowledge")
    public String acknowledgeDispute(@AuthenticationPrincipal UserPrincipal principal,
                                     @PathVariable Long id,
                                     RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            disputeService.acknowledgeDispute(id, buyer);
            flash.addFlashAttribute("successMessage",
                    "Your acknowledgement has been recorded for the dispute on transaction ID: "
                            + id + ". An admin can now resolve it.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer marks a return as shipped (ACCEPTED → IN_TRANSIT), recording the
     * carrier they engaged — the buyer is the shipper in the return direction
     * (amended Stage 3b). Cost is optional, recorded for reference only. The
     * service verifies the buyer and the ACCEPTED state. Section 4.2.
     */
    @PostMapping("/transactions/{id}/return-ship")
    public String shipReturn(@AuthenticationPrincipal UserPrincipal principal,
                             @PathVariable Long id,
                             @RequestParam("returnId") Long returnId,
                             @RequestParam("carrierName") String carrierName,
                             @RequestParam("carrierPhone") String carrierPhone,
                             @RequestParam(value = "cost", required = false) BigDecimal cost,
                             @RequestParam(value = "vehicleReg", required = false) String vehicleReg,                             @RequestParam(value = "trackingNumber", required = false) String trackingNumber,
                             @RequestParam(value = "senderPhone", required = false) String senderPhone,
                             RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            returnService.markShipped(returnId, buyer, carrierName, carrierPhone, cost, vehicleReg, trackingNumber, senderPhone);
            flash.addFlashAttribute("successMessage",
                    "Return marked as shipped for Transaction ID: " + id
                            + ". The seller will confirm receipt and your refund will be released.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer confirms receipt of the return fee the seller transferred (third
     * handshake step, Section 4.3). This is the gate that unlocks markShipped
     * for a seller-fault return — the buyer checks the transfer against their
     * bank using the reference, then confirms. The service re-checks party,
     * ACCEPTED state, fee-owed, and that the seller marked it sent first.
     */
    @PostMapping("/transactions/{id}/return-confirm-fee")
    public String confirmReturnFee(@AuthenticationPrincipal UserPrincipal principal,
                                   @PathVariable Long id,
                                   @RequestParam("returnId") Long returnId,
                                   RedirectAttributes flash) {
        User buyer = principal.getUser();
        try {
            returnService.confirmFeeReceived(returnId, buyer);
            flash.addFlashAttribute("successMessage",
                    "Return fee confirmed for Transaction ID: " + id
                            + ". You can now ship the item back.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer proposes the return fee agreed off-platform (fee-agreement
     * attestation). Mutable until the seller accepts; a decline clears it
     * for re-proposal.
     */
    @PostMapping("/transactions/{id}/return-propose-fee")
    public String proposeReturnFee(@AuthenticationPrincipal UserPrincipal principal,
                                   @PathVariable Long id,
                                   @RequestParam("returnId") Long returnId,
                                   @RequestParam("fee") BigDecimal fee,
                                   RedirectAttributes flash) {
        try {
            returnService.proposeFee(returnId, principal.getUser(), fee);
            flash.addFlashAttribute("successMessage",
                    "Proposed fee submitted for Transaction ID: " + id
                            + ". The seller has been asked to accept it if it matches what you "
                            + "agreed.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer answers the seller's fee-cover request (responsibility transfer).
     * Accept dissolves the fee machinery and unlocks shipping immediately;
     * decline resumes the default seller-pays flow. Either answer is final.
     */
    @PostMapping("/transactions/{id}/return-respond-fee-cover")
    public String respondFeeCover(@AuthenticationPrincipal UserPrincipal principal,
                                  @PathVariable Long id,
                                  @RequestParam("returnId") Long returnId,
                                  @RequestParam("accept") boolean accept,
                                  RedirectAttributes flash) {
        try {
            returnService.respondBuyerFeeCover(returnId, principal.getUser(), accept);
            flash.addFlashAttribute("successMessage", accept
                    ? "You've agreed to cover the return shipping fee for Transaction ID: " + id
                    + ". You can ship the item back now."
                    : "Request declined for Transaction ID: " + id
                    + ". The seller remains responsible for the return shipping fee.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer reports that the seller won't confirm receipt of the mandated return
     * (Stage 2, report-window redesign). Non-performance report — the IN_TRANSIT
     * mirror of the seller's return-report-not-shipped: there the seller reports
     * the buyer's ACCEPTED-state non-performance; here the buyer reports the
     * seller's IN_TRANSIT-state non-performance (item shipped, seller sitting on
     * it without confirming, buyer's refund frozen). Starts the seller's cure
     * window; if it elapses without a confirm, the admin may force-complete the
     * return and release the buyer's refund. Service gates it to a mandated
     * return in IN_TRANSIT with no prior won't-confirm report and no pending
     * wrong-item report. Mirrors the seller-side report handler's shape.
     */
    @PostMapping("/transactions/{id}/return-report-not-confirmed")
    public String reportSellerWontConfirm(@AuthenticationPrincipal UserPrincipal principal,
                                          @PathVariable Long id,
                                          @RequestParam("returnId") Long returnId,
                                          @RequestParam(value = "note", required = false) String note,
                                          RedirectAttributes flash) {
        try {
            returnService.reportSellerWontConfirm(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Report submitted for Transaction ID: " + id
                            + ". The seller has been asked to confirm receipt within the cure "
                            + "window; if they don't, an admin may release your refund.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer reports that the seller never accepted the mandated return — never
     * provided a return address, leaving the buyer stuck at REQUESTED (Stage 2c
     * hardening). Opens the seller's accept-or-contest response window. If the
     * seller stays silent past it (or contests without merit), an admin may rule
     * a seller forfeiture — the buyer keeps the item AND the refund. Service
     * gates it to a mandated return in REQUESTED with no prior report.
     */
    @PostMapping("/transactions/{id}/return-report-not-accepted")
    public String reportSellerNeverAccepted(@AuthenticationPrincipal UserPrincipal principal,
                                            @PathVariable Long id,
                                            @RequestParam("returnId") Long returnId,
                                            @RequestParam(value = "note", required = false) String note,
                                            RedirectAttributes flash) {
        try {
            returnService.reportSellerNeverAccepted(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Report submitted for Transaction ID: " + id
                            + ". The seller has been asked to accept or contest within the response "
                            + "window; if they don't, an admin may rule in your favour.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer reports that the seller accepted the return but is stalling the
     * return-fee handshake — they provided an address but haven't sent the
     * shipping fee, so the buyer still can't ship (Obs 11). The ACCEPTED-state
     * sibling of the never-accepted report above. Lighter mechanism (Option B):
     * it flags for admin attention and nudges the seller, but opens no response
     * window and arms no forfeiture — the success copy reflects that (no
     * "rule in your favour" promise). Service gates it to a mandated return in
     * ACCEPTED with a seller-owed fee not yet marked sent, and no prior report.
     */
    @PostMapping("/transactions/{id}/return-report-fee-stall")
    public String reportFeeStall(@AuthenticationPrincipal UserPrincipal principal,
                                 @PathVariable Long id,
                                 @RequestParam("returnId") Long returnId,
                                 @RequestParam(value = "note", required = false) String note,
                                 RedirectAttributes flash) {
        try {
            returnService.reportFeeStall(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Report submitted for Transaction ID: " + id
                            + ". The seller has been asked to send the return shipping fee, and an "
                            + "admin has been notified.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer reports that the return fee the seller marked sent doesn't match what
     * actually arrived (fee-shortfall stuck-state fix). The buyer's voice in the
     * feeSentAt != null, feeConfirmedAt == null window — where previously they
     * had only "confirm fee received," which they can't honestly press if the
     * amount is short or absent. Closes the dead-end where a seller marks the fee
     * sent but transfers less than agreed and files feeNotConfirmedReportedAt
     * against the buyer, who had no counter-channel. Lighter mechanism (Option B):
     * it nudges the seller to check the transfer and flags an admin, but opens no
     * response window and arms no terminal — the success copy makes no ruling
     * promise. Coexists with the seller's fee-confirm report (both can be true at
     * once — that is the contested stuck-state). Service gates it to a mandated
     * return in ACCEPTED with a seller-owed fee marked sent, not yet confirmed,
     * and no prior dispute on this return.
     */
    @PostMapping("/transactions/{id}/return-report-fee-amount-disputed")
    public String reportFeeAmountDisputed(@AuthenticationPrincipal UserPrincipal principal,
                                          @PathVariable Long id,
                                          @RequestParam("returnId") Long returnId,
                                          @RequestParam(value = "note", required = false) String note,
                                          RedirectAttributes flash) {
        try {
            returnService.reportFeeAmountDisputed(returnId, principal.getUser(), note);
            flash.addFlashAttribute("successMessage",
                    "Report submitted for Transaction ID: " + id
                            + ". The seller has been asked to check the transfer, and an admin has "
                            + "been notified.");
        } catch (EntityValidationException | InvalidStateException | AccessDeniedException e) {
            flash.addFlashAttribute("errorMessage", e.getMessage());
        }
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer uploads an evidence file on a mandated return (proof-upload stage).
     * The evidence PURPOSE is derived server-side by EvidenceService from the
     * return's report state (delivery proof for a not-arrived report; return-
     * contents proof for a wrong-item report; fee-transfer proof in a contested
     * fee state) — never trusted from the form. Tika-validated, stored on
     * Cloudinary as an authenticated asset; write-once (no delete endpoint).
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
        return "redirect:/buyer/transactions/" + id;
    }

    /**
     * Buyer views one evidence file: authorization checked (party-or-admin,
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
            return "redirect:/buyer/transactions/" + id;
        }
    }

    /**
     * Buyer uploads forward-leg dispute evidence (item wrong/damaged/missing
     * parts). Purpose is derived server-side (ITEM_CONDITION_PROOF); gate is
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
        return "redirect:/buyer/transactions/" + id;
    }



    // ── Helpers ──────────────────────────────────────────────────────────

    private static CreateTransactionRequest emptyRequest() {
        return new CreateTransactionRequest(null, "", "", null, null, null, "", null, "");
    }

    // Field order matches the SendInviteRequest record declaration exactly:
    // recipientIdentifier, itemTitle, itemDescription, agreedAmount, deliveryMode,
    // deliveryDeadline, deliveryAddress, pickupType, pickupLocation, message.
    private static SendInviteRequest emptySendInviteRequest() {
        return new SendInviteRequest("", "", "", null, null, null, "", null, "", "");
    }

    /**
     * Builds the dispute/return overlay badge map (obs 2/3) for a user's
     * dashboard in two batch queries — txId → BadgeOverlay (absent = no
     * overlay). Avoids an N+1 over the row list (Transaction has no dispute/
     * return back-collection, so a per-row read would be two queries each). The
     * booleans are derived from the SAME status sets the detail pages use
     * (ACTIVE_DISPUTE_STATUSES via the dispute-ids query; the in-progress return
     * set), so a row badges identically on the dashboard and its detail page.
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
}