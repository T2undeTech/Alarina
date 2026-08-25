package com.alarina.controller;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.*;
import com.alarina.model.enums.DisputeOutcome;
import com.alarina.model.enums.DisputeStatus;
import com.alarina.model.enums.EscrowStatus;
import com.alarina.model.enums.FaultType;
import com.alarina.model.enums.KycStatus;
import com.alarina.model.enums.ReturnStatus;
import com.alarina.model.enums.TransactionStatus;
import com.alarina.controller.dto.UserManagementView;
import com.alarina.service.FraudReportService;
import com.alarina.repository.DisputeRepository;
import com.alarina.repository.EscrowRecordRepository;
import com.alarina.repository.ModerationEventRepository;
import com.alarina.repository.ReturnRequestRepository;
import com.alarina.repository.TransactionRepository;
import com.alarina.repository.UserRepository;
import com.alarina.service.ModerationService;
import com.alarina.service.LockedCodeAdminService;
import com.alarina.service.AuditService;
import com.alarina.repository.DeliveryConfirmationRepository;
import com.alarina.repository.AuditLogRepository;
import com.alarina.model.enums.AuditAction;
import com.alarina.config.EscrowConstants;
import java.time.Instant;
import java.util.ArrayList;
import org.springframework.data.domain.Sort;
import java.util.EnumSet;
import com.alarina.security.UserPrincipal;
import com.alarina.service.DisputeService;
import com.alarina.service.EvidenceService;
import com.alarina.service.KycService;
import com.alarina.service.ReturnService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ResponseBody;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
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
    private final ReturnService returnService;
    private final EvidenceService evidenceService;
    private final TransactionRepository transactionRepository;
    private final ReturnRequestRepository returnRequestRepository;
    private final EscrowRecordRepository escrowRecordRepository;
    private final DisputeRepository disputeRepository;
    private final UserRepository userRepository;
    private final ModerationService moderationService;
    private final ModerationEventRepository moderationEventRepository;
    private final FraudReportService fraudReportService;
    private final LockedCodeAdminService lockedCodeAdminService;
    private final DeliveryConfirmationRepository deliveryConfirmationRepository;
    private final AuditLogRepository auditLogRepository;
    private final com.alarina.service.NotificationService notificationService;

    private static final ZoneId WAT = ZoneId.of("Africa/Lagos");
    private static final DateTimeFormatter LOCAL_DT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm");

    /** The dispute statuses that count as "open" for the admin counts. */
    private static final java.util.Set<DisputeStatus> OPEN_DISPUTE_STATUSES =
            EnumSet.of(DisputeStatus.OPEN, DisputeStatus.UNDER_REVIEW, DisputeStatus.DEFERRED);

    /**
     * The return statuses that count as "open" — the return is still in
     * progress. Excludes the terminals (COMPLETED, REJECTED, VOIDED,
     * SELLER_FORFEITED) and ESCALATED (which is counted as an open DISPUTE, not
     * an open return, to avoid double-counting the same case).
     */
    private static final java.util.Set<ReturnStatus> OPEN_RETURN_STATUSES =
            EnumSet.of(ReturnStatus.REQUESTED, ReturnStatus.ACCEPTED, ReturnStatus.IN_TRANSIT);

    public AdminController(KycService kycService, DisputeService disputeService,
                           ReturnService returnService,
                           EvidenceService evidenceService,
                           TransactionRepository transactionRepository,
                           ReturnRequestRepository returnRequestRepository,
                           EscrowRecordRepository escrowRecordRepository,
                           DisputeRepository disputeRepository,
                           UserRepository userRepository,
                           ModerationService moderationService,
                           ModerationEventRepository moderationEventRepository,
                           FraudReportService fraudReportService,
                           LockedCodeAdminService lockedCodeAdminService,
                           DeliveryConfirmationRepository deliveryConfirmationRepository,
                           AuditLogRepository auditLogRepository,
                           com.alarina.service.NotificationService notificationService) {
        this.kycService = kycService;
        this.disputeService = disputeService;
        this.returnService = returnService;
        this.evidenceService = evidenceService;
        this.transactionRepository = transactionRepository;
        this.returnRequestRepository = returnRequestRepository;
        this.escrowRecordRepository = escrowRecordRepository;
        this.disputeRepository = disputeRepository;
        this.userRepository = userRepository;
        this.moderationService = moderationService;
        this.moderationEventRepository = moderationEventRepository;
        this.fraudReportService = fraudReportService;
        this.lockedCodeAdminService = lockedCodeAdminService;
        this.deliveryConfirmationRepository = deliveryConfirmationRepository;
        this.auditLogRepository = auditLogRepository;
        this.notificationService = notificationService;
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
        model.addAttribute("openDisputeCount",
                disputeRepository.countByStatusIn(OPEN_DISPUTE_STATUSES));
        model.addAttribute("openReturnCount",
                returnRequestRepository.countByStatusIn(OPEN_RETURN_STATUSES));
        model.addAttribute("openFraudCount", fraudReportService.openReportCount());
        return "admin/dashboard";
    }

    /**
     * Admin transaction search (the top-bar box). Matches the term against
     * item title, both parties' names and emails, and the exact transaction ID
     * when the term is numeric. Results are rich rows only — there is no admin
     * single-transaction page to link to, so an admin who needs to act reaches
     * a transaction through its dispute or return.
     */
    @GetMapping("/search")
    public String search(@RequestParam(required = false) String q,
                         @AuthenticationPrincipal UserPrincipal principal,
                         Model model) {
        model.addAttribute("user", principal.getUser());
        String term = (q != null) ? q.trim() : "";
        model.addAttribute("searchQuery", term);

        if (!term.isEmpty()) {
            Long idTerm = null;
            try {
                idTerm = Long.valueOf(term);
            } catch (NumberFormatException ignored) {
                // term isn't a number — search the text fields only
            }
            model.addAttribute("results", transactionRepository.searchTransactions(term, idTerm));
        } else {
            model.addAttribute("results", java.util.List.of());
        }
        return "admin/search-results";
    }

    // ── Admin statistics dashboard ───────────────────────────────────────

    /**
     * JSON data feed for the statistics charts, fetched by JavaScript after the
     * page loads. @ResponseBody writes the Map straight out as JSON (not a view
     * name). LinkedHashMap keeps the chart slices/bars in a sensible fixed order.
     * Every count is a live database query; the two money sums coalesce a JPQL
     * null (no matching rows) to zero.
     */
    @GetMapping("/stats/data")
    @ResponseBody
    public ResponseEntity<Map<String, Object>> statsData() {
        Map<String, Object> stats = new HashMap<>();

        // Transactions by status (doughnut) — every real status, fixed order.
        Map<String, Long> txByStatus = new LinkedHashMap<>();
        for (TransactionStatus s : TransactionStatus.values()) {
            txByStatus.put(s.name(), transactionRepository.countByStatus(s));
        }
        stats.put("transactionsByStatus", txByStatus);

        // Returns by status (bar) — every real status, fixed order.
        Map<String, Long> returnsByStatus = new LinkedHashMap<>();
        for (ReturnStatus s : ReturnStatus.values()) {
            returnsByStatus.put(s.name(), returnRequestRepository.countByStatus(s));
        }
        stats.put("returnsByStatus", returnsByStatus);

        // Total money currently held in escrow (HELD records).
        BigDecimal held = escrowRecordRepository.sumHeldAmountByStatus(EscrowStatus.HELD);
        stats.put("totalEscrowHeld", held != null ? held : BigDecimal.ZERO);

        // Platform fee revenue = escrowFee summed over COMPLETED transactions.
        BigDecimal feeRevenue =
                transactionRepository.sumEscrowFeeByStatus(TransactionStatus.COMPLETED);
        stats.put("feeRevenue", feeRevenue != null ? feeRevenue : BigDecimal.ZERO);

        return ResponseEntity.ok(stats);
    }

    /**
     * The returns oversight page — every return in the system, newest first,
     * each linking to the dispute that owns it so the admin can act. The
     * template is created in a later batch.
     */
    @GetMapping("/returns")
    public String returnsOversight(@AuthenticationPrincipal UserPrincipal principal,
                                   Model model) {
        model.addAttribute("user", principal.getUser());
        model.addAttribute("allReturns",
                returnRequestRepository.findAllByOrderByCreatedAtDesc());
        return "admin/returns";
    }

    // ── User management (moderation) ─────────────────────────────────────

    /**
     * The admin User Management list: every user with their role, current
     * moderation status (derived), transaction count, and joined date. The
     * status label follows the agreed precedence (Deactivated > Suspended >
     * Restricted > Warned > Active), computed here so the template stays simple.
     */
    @GetMapping("/users")
    public String userManagement(@AuthenticationPrincipal UserPrincipal principal,
                                 Model model) {
        java.util.List<UserManagementView> rows = new ArrayList<>();
        for (com.alarina.model.entity.User u :
                userRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt"))) {
            rows.add(new UserManagementView(
                    u.getId(),
                    u.getFullName(),
                    u.getEmail(),
                    u.getRole().name(),
                    deriveStatus(u),
                    u.getKycStatus().name(),
                    transactionRepository.countByBuyerOrSeller(u),
                    u.getCreatedAt()));
        }
        model.addAttribute("user", principal.getUser());
        model.addAttribute("userRows", rows);
        return "admin/users";
    }

    /**
     * The single displayed moderation status for a user, by severity precedence:
     * Deactivated > Suspended > Restricted > Warned > Active. Suspension and
     * restriction count only while their deadline is in the future (an expired
     * one is no longer that status). "Warned" shows when the user has at least
     * one warning event and none of the stronger states apply.
     */
    private String deriveStatus(com.alarina.model.entity.User u) {
        Instant now = Instant.now();
        if (!u.isEnabled()) {
            return "Deactivated";
        }
        if (u.getSuspendedUntil() != null && u.getSuspendedUntil().isAfter(now)) {
            return "Suspended";
        }
        if (u.getRestrictedUntil() != null && u.getRestrictedUntil().isAfter(now)) {
            return "Restricted";
        }
        if (moderationEventRepository.countByUser(u) > 0) {
            return "Warned";
        }
        return "Active";
    }

    /** A single user's moderation panel: details, status, history, action forms. */
    @GetMapping("/users/{userId}")
    public String manageUser(@PathVariable Long userId,
                             @AuthenticationPrincipal UserPrincipal principal,
                             Model model,
                             RedirectAttributes redirectAttributes) {
        com.alarina.model.entity.User target = userRepository.findById(userId).orElse(null);
        if (target == null) {
            redirectAttributes.addFlashAttribute("errorMessage", "That user could not be found.");
            return "redirect:/admin/users";
        }
        model.addAttribute("user", principal.getUser());
        model.addAttribute("target", target);
        model.addAttribute("status", deriveStatus(target));
        model.addAttribute("transactionCount",
                transactionRepository.countByBuyerOrSeller(target));
        model.addAttribute("history", moderationService.historyFor(userId));
        // THE SEAM: reports against this user, shown beside the levers. An admin
        // reading a report can act on it without leaving the page — a separate
        // queue they must cross-reference by hand is the fragmentation the
        // unified moderation history exists to prevent.
        model.addAttribute("reportsAgainst", fraudReportService.reportsAgainst(target));
        model.addAttribute("reportsFiledCount", fraudReportService.countFiledBy(target));
        // Pre-fill the restrict/suspend "until" pickers with a sensible default
        // (7 days out), in WAT local form — same pattern as the dispute forms.
        model.addAttribute("defaultUntilLocal",
                LocalDateTime.ofInstant(
                        Instant.now().plus(7, ChronoUnit.DAYS), WAT).format(LOCAL_DT));
        return "admin/user-manage";
    }

    @PostMapping("/users/{userId}/warn")
    public String warn(@PathVariable Long userId,
                       @AuthenticationPrincipal UserPrincipal principal,
                       @RequestParam(required = false) String reason,
                       RedirectAttributes redirectAttributes) {
        try {
            moderationService.warnUser(userId, principal.getUser(), reason);
            redirectAttributes.addFlashAttribute("successMessage", "Warning issued.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/users/" + userId;
    }

    @PostMapping("/users/{userId}/restrict")
    public String restrict(@PathVariable Long userId,
                           @AuthenticationPrincipal UserPrincipal principal,
                           @RequestParam(required = false) String until,
                           @RequestParam(required = false) String reason,
                           RedirectAttributes redirectAttributes) {
        try {
            moderationService.restrictUser(userId, principal.getUser(),
                    parseUntil(until), reason);
            redirectAttributes.addFlashAttribute("successMessage", "User restricted.");
        } catch (DateTimeParseException ex) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "That restriction end date/time could not be read.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/users/" + userId;
    }

    @PostMapping("/users/{userId}/lift-restriction")
    public String liftRestriction(@PathVariable Long userId,
                                  @AuthenticationPrincipal UserPrincipal principal,
                                  RedirectAttributes redirectAttributes) {
        try {
            moderationService.liftRestriction(userId, principal.getUser());
            redirectAttributes.addFlashAttribute("successMessage", "Restriction lifted.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/users/" + userId;
    }

    @PostMapping("/users/{userId}/suspend")
    public String suspend(@PathVariable Long userId,
                          @AuthenticationPrincipal UserPrincipal principal,
                          @RequestParam(required = false) String until,
                          @RequestParam(required = false) String reason,
                          RedirectAttributes redirectAttributes) {
        try {
            moderationService.suspendUser(userId, principal.getUser(),
                    parseUntil(until), reason);
            redirectAttributes.addFlashAttribute("successMessage", "User suspended.");
        } catch (DateTimeParseException ex) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "That suspension end date/time could not be read.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/users/" + userId;
    }

    @PostMapping("/users/{userId}/lift-suspension")
    public String liftSuspension(@PathVariable Long userId,
                                 @AuthenticationPrincipal UserPrincipal principal,
                                 RedirectAttributes redirectAttributes) {
        try {
            moderationService.liftSuspension(userId, principal.getUser());
            redirectAttributes.addFlashAttribute("successMessage", "Suspension lifted.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/users/" + userId;
    }

    @PostMapping("/users/{userId}/deactivate")
    public String deactivate(@PathVariable Long userId,
                             @AuthenticationPrincipal UserPrincipal principal,
                             @RequestParam(required = false) String reason,
                             RedirectAttributes redirectAttributes) {
        try {
            moderationService.deactivateUser(userId, principal.getUser(), reason);
            redirectAttributes.addFlashAttribute("successMessage", "Account deactivated.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/users/" + userId;
    }

    @PostMapping("/users/{userId}/reactivate")
    public String reactivate(@PathVariable Long userId,
                             @AuthenticationPrincipal UserPrincipal principal,
                             RedirectAttributes redirectAttributes) {
        try {
            moderationService.reactivateUser(userId, principal.getUser());
            redirectAttributes.addFlashAttribute("successMessage", "Account reactivated.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/users/" + userId;
    }

    // ── Fraud reports ─────────────────────────────────────────────────────

    /** The fraud-report queue: every report, newest first. */
    @GetMapping("/fraud")
    public String fraudQueue(@AuthenticationPrincipal UserPrincipal principal,
                             Model model) {
        model.addAttribute("user", principal.getUser());
        model.addAttribute("reports", fraudReportService.allReports());
        return "admin/fraud-queue";
    }

    /** One report in full, with the reporter's account and the admin's controls. */
    @GetMapping("/fraud/{reportId}")
    public String fraudReport(@PathVariable Long reportId,
                              @AuthenticationPrincipal UserPrincipal principal,
                              Model model,
                              RedirectAttributes redirectAttributes) {
        FraudReport report;
        try {
            report = fraudReportService.findById(reportId);
        } catch (EntityValidationException ex) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "That report could not be found.");
            return "redirect:/admin/fraud";
        }
        model.addAttribute("user", principal.getUser());
        model.addAttribute("report", report);
        // How many reports this person has filed overall — an admin should be
        // able to spot a serial false-reporter without leaving the page.
        model.addAttribute("reporterFiledCount",
                fraudReportService.countFiledBy(report.getReporter()));
        // And how many have been filed against the reported user.
        model.addAttribute("reportedAgainstCount",
                fraudReportService.countAgainst(report.getReported()));
        return "admin/fraud-report";
    }

    @PostMapping("/fraud/{reportId}/review")
    public String takeFraudReportUnderReview(@PathVariable Long reportId,
                                             RedirectAttributes redirectAttributes) {
        try {
            fraudReportService.takeUnderReview(reportId);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Report taken under review.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/fraud/" + reportId;
    }

    @PostMapping("/fraud/{reportId}/close")
    public String closeFraudReport(@PathVariable Long reportId,
                                   @AuthenticationPrincipal UserPrincipal principal,
                                   @RequestParam(required = false) String adminNote,
                                   RedirectAttributes redirectAttributes) {
        try {
            fraudReportService.closeReport(reportId, principal.getUser(), adminNote);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Report closed. The reporter has been told it was reviewed — nothing "
                            + "about the outcome.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/fraud/" + reportId;
    }

    // ── Locked delivery/return codes ────────────────────────────────────
    // A code locks after MAX_WRONG_CODE_ATTEMPTS wrong guesses. This queue
    // lists the currently-locked ones so an admin can reset a legitimate
    // lockout. Each row shows the failed-attempt audit context (IP + time +
    // description) as the identity check before resetting.

    @GetMapping("/locked-codes")
    public String lockedCodes(@AuthenticationPrincipal UserPrincipal principal, Model model) {
        int threshold = EscrowConstants.MAX_WRONG_CODE_ATTEMPTS;

        List<DeliveryConfirmation> lockedDeliveries =
                deliveryConfirmationRepository
                        .findByFailedAttemptsGreaterThanEqualAndConfirmedFalse(threshold);

        // Locked returns, minus terminal statuses (a finished return isn't "locked").
        List<ReturnRequest> lockedReturns =
                returnRequestRepository.findByReturnCodeFailedAttemptsGreaterThanEqual(threshold)
                        .stream()
                        .filter(r -> OPEN_RETURN_STATUSES.contains(r.getStatus()))
                        .toList();

        // Per-item failed-attempt context (E1b), keyed by target reference.
        Map<String, List<AuditLog>> failureContext = new HashMap<>();
        for (DeliveryConfirmation dc : lockedDeliveries) {
            String key = "transaction:" + dc.getTransaction().getId();
            failureContext.put(key, auditLogRepository
                    .findByTargetReferenceAndActionOrderByCreatedAtDesc(
                            key, AuditAction.VERIFICATION_FAILED));
        }
        for (ReturnRequest rr : lockedReturns) {
            String key = "return:" + rr.getId();
            failureContext.put(key, auditLogRepository
                    .findByTargetReferenceAndActionOrderByCreatedAtDesc(
                            key, AuditAction.VERIFICATION_FAILED));
        }

        model.addAttribute("user", principal.getUser());
        model.addAttribute("lockedDeliveries", lockedDeliveries);
        model.addAttribute("lockedReturns", lockedReturns);
        model.addAttribute("failureContext", failureContext);
        return "admin/locked-codes";
    }

    @PostMapping("/locked-codes/delivery/{txId}/reset")
    public String resetDeliveryLock(@PathVariable Long txId,
                                    @AuthenticationPrincipal UserPrincipal principal,
                                    RedirectAttributes redirectAttributes) {
        try {
            User enterer = lockedCodeAdminService.resetForwardLock(txId, principal.getUser());
            notificationService.createInAppNotification(enterer,
                    "Delivery code unlocked",
                    "The code for Transaction ID: " + txId + " has been unlocked. "
                            + "You can enter it again to confirm.");
            redirectAttributes.addFlashAttribute("successMessage",
                    "Delivery code unlocked for transaction " + txId + ".");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/locked-codes";
    }

    @PostMapping("/locked-codes/return/{returnId}/reset")
    public String resetReturnLock(@PathVariable Long returnId,
                                  @AuthenticationPrincipal UserPrincipal principal,
                                  RedirectAttributes redirectAttributes) {
        try {
            User enterer = lockedCodeAdminService.resetReturnLock(returnId, principal.getUser());
            notificationService.createInAppNotification(enterer,
                    "Return code unlocked",
                    "The return collection code for return " + returnId
                            + " has been unlocked. You can enter it again to confirm receipt.");
            redirectAttributes.addFlashAttribute("successMessage",
                    "Return code unlocked for return " + returnId + ".");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/locked-codes";
    }

    /** Parse a datetime-local string (WAT) to Instant, mirroring the dispute forms. */
    private Instant parseUntil(String local) {
        if (local == null || local.isBlank()) {
            throw new EntityValidationException("An end date/time is required.");
        }
        return LocalDateTime.parse(local.trim()).atZone(WAT).toInstant();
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
                        || d.getStatus() == DisputeStatus.UNDER_REVIEW
                        || d.getStatus() == DisputeStatus.DEFERRED)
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
            Dispute dispute = disputeService.fetchForViewer(id, principal.getUser());
            model.addAttribute("user", principal.getUser());
            model.addAttribute("dispute", dispute);
            model.addAttribute("defaultDeferralLocal",
                    LocalDateTime.ofInstant(
                                    disputeService.defaultDeferralUntil(dispute.getTransaction()), WAT)
                            .format(LOCAL_DT));
            model.addAttribute("deliveryDeadlineDays", ChronoUnit.DAYS.between(
                    LocalDate.now(WAT), dispute.getTransaction().getDeliveryDeadline()));
            model.addAttribute("disputeMessages",
                    disputeService.messagesForDispute(dispute));

            // Proof-upload (forward leg): evidence on the dispute itself.
            model.addAttribute("disputeEvidenceFiles",
                    evidenceService.listForDispute(dispute.getId()));

            // Return context (Section 4.2 Stage 3c): the latest return on this
            // dispute's transaction, read-only. One active dispute and one open
            // mandated return per transaction are both enforced, so the latest
            // return is the relevant one here.
            Optional<ReturnService.ReturnSummary> returnSummary =
                    returnService.latestReturnForTransaction(dispute.getTransaction());
            model.addAttribute("returnRequest",
                    returnSummary.map(ReturnService.ReturnSummary::request).orElse(null));
            model.addAttribute("returnFromDispute",
                    returnSummary.map(ReturnService.ReturnSummary::fromDispute).orElse(false));
            model.addAttribute("returnLogistics",
                    returnSummary.map(ReturnService.ReturnSummary::logistics).orElse(null));
            model.addAttribute("returnFeeOwed",
                    returnSummary.map(ReturnService.ReturnSummary::feeOwed).orElse(false));

            // Proof-upload: all evidence on the return, oldest first, uploader
            // join-fetched. Empty list when there is no return or no evidence.
            List<com.alarina.model.entity.EvidenceFile> returnEvidence =
                    returnSummary.map(s -> evidenceService.listForReturn(s.request().getId()))
                            .orElse(List.of());
            model.addAttribute("evidenceFiles", returnEvidence);

            // Contested-fee terminal: whether FEE_TRANSFER_PROOF exists — the
            // template's render-time hint for the Ruling B button (the service
            // re-validates via existsByReturnRequestIdAndPurpose at action time;
            // this reuses the fetched list rather than querying again).
            model.addAttribute("feeTransferProofExists",
                    returnEvidence.stream().anyMatch(e ->
                            e.getPurpose() == com.alarina.model.enums.EvidencePurpose.FEE_TRANSFER_PROOF));

            // Contested-fee terminal: whether the final-notice cure window has
            // elapsed. Render-time hint only (mirrors keepBothElapsed — Thymeleaf
            // can't compare an Instant to now); adminRuleFeeForfeiture re-validates
            // the same deadline at action time.
            ReturnRequest rrFee = returnSummary
                    .map(ReturnService.ReturnSummary::request).orElse(null);
            boolean feeCureElapsed = rrFee != null
                    && rrFee.getFeeCureNoticeAt() != null
                    && rrFee.getFeeCureDeadline() != null
                    && Instant.now().isAfter(rrFee.getFeeCureDeadline());
            model.addAttribute("feeCureElapsed", feeCureElapsed);

            // Fee never-sent terminal: whether the seller-court cure clock is
            // both RUNNING and ELAPSED — the render hint for the never-sent
            // forfeiture lever. A non-null deadline means running (the paused
            // state banks a remainder and nulls the deadline, so paused clocks
            // read false here by construction). Render-time hint only; the
            // service re-derives the court and re-checks the deadline at
            // action time.
            boolean feeNeverSentForfeitureElapsed = rrFee != null
                    && returnSummary.map(ReturnService.ReturnSummary::feeOwed).orElse(false)
                    && rrFee.getFeeStallReportedAt() != null
                    && rrFee.getFeeSentAt() == null
                    && rrFee.getFeeStallCureDeadline() != null
                    && Instant.now().isAfter(rrFee.getFeeStallCureDeadline());
            model.addAttribute("feeNeverSentForfeitureElapsed", feeNeverSentForfeitureElapsed);

            // Stage 2c: default hold-until for the delivery-hold form's datetime
            // picker — now + the default horizon, in WAT local form, mirroring
            // defaultDeferralLocal. The service applies the same default when the
            // field is blank; this just pre-fills the picker.
            model.addAttribute("defaultReturnHoldLocal",
                    LocalDateTime.ofInstant(
                                    Instant.now().plus(
                                            com.alarina.config.EscrowConstants.RETURN_HOLD_DEFAULT_HOURS,
                                            ChronoUnit.HOURS),
                                    WAT)
                            .format(LOCAL_DT));

            // Stage 2c hardening: whether the seller's accept-or-contest response
            // window has elapsed (Route 1 to keep-both — willful silence). Computed
            // here because Thymeleaf can't compare an Instant to "now"; this is the
            // SAME comparison adminKeepBothForSellerNonAcceptance re-validates at
            // action time, so the button's render-time visibility and the service
            // gate read the same field. Best-effort UX hint only — the service is
            // the truth (render→click gap). False when no report exists or no
            // deadline is set.
            ReturnRequest rr = returnSummary
                    .map(ReturnService.ReturnSummary::request).orElse(null);
            boolean keepBothElapsed = rr != null
                    && rr.getSellerNeverAcceptedReportedAt() != null
                    && rr.getSellerAcceptResponseDeadline() != null
                    && Instant.now().isAfter(rr.getSellerAcceptResponseDeadline());
            model.addAttribute("keepBothElapsed", keepBothElapsed);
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
                    "Dispute ID: " + id + " is now under review.");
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
                                 @RequestParam(required = false, defaultValue = "false")
                                     boolean requireReturn,
                                 RedirectAttributes redirectAttributes) {
        try {
            disputeService.resolve(id, principal.getUser(), outcome, buyerNote, sellerNote,
                    partialRefundAmount, faultType, requireReturn);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Dispute ID: " + id + " resolved (" + outcome.name() + ").");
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
                    "Dispute ID: " + id + " has been closed.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    @PostMapping("/disputes/{id}/defer")
    public String deferDispute(@PathVariable Long id,
                               @AuthenticationPrincipal UserPrincipal principal,
                               @RequestParam(required = false) String deferredUntil,
                               RedirectAttributes redirectAttributes) {
        try {
            Instant until = null;
            if (deferredUntil != null && !deferredUntil.isBlank()) {
                until = LocalDateTime.parse(deferredUntil.trim()).atZone(WAT).toInstant();
            }
            disputeService.deferDispute(id, principal.getUser(), until);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Dispute ID: " + id + " has been placed on hold.");
        } catch (DateTimeParseException ex) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "That hold-until date/time could not be read.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    @PostMapping("/disputes/{id}/resume")
    public String resumeDispute(@PathVariable Long id,
                                @AuthenticationPrincipal UserPrincipal principal,
                                RedirectAttributes redirectAttributes) {
        try {
            disputeService.resumeDispute(id, principal.getUser());
            redirectAttributes.addFlashAttribute("successMessage",
                    "The hold on Dispute ID: " + id + " has been lifted; it's back under review.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    // ── Admin levers on a stalled mandated return (#16) ─────────────────

    /**
     * Admin force-completes a stalled mandated return (IN_TRANSIT, seller hasn't
     * confirmed) — releases the buyer's refund the seller's inaction is
     * blocking. Redirects back to the dispute detail that owns this return.
     */
    @PostMapping("/disputes/{id}/return/{returnId}/force-complete")
    public String forceCompleteReturn(@PathVariable Long id,
                                      @PathVariable Long returnId,
                                      @AuthenticationPrincipal UserPrincipal principal,
                                      RedirectAttributes redirectAttributes) {
        try {
            returnService.adminForceCompleteReturn(returnId, principal.getUser());
            redirectAttributes.addFlashAttribute("successMessage",
                    "Return force-completed — the buyer's refund has been released.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * Admin voids a stalled mandated return for buyer non-performance (ACCEPTED,
     * no shipment recorded) — escrow stays with the seller. The note is
     * mandatory: it records the "treating this as non-performance" judgment on
     * what is ambiguous evidence (ACCEPTED means "no shipment recorded", not
     * "definitely never shipped").
     */
    @PostMapping("/disputes/{id}/return/{returnId}/void")
    public String voidReturn(@PathVariable Long id,
                             @PathVariable Long returnId,
                             @AuthenticationPrincipal UserPrincipal principal,
                             @RequestParam(required = false) String note,
                             RedirectAttributes redirectAttributes) {
        try {
            returnService.adminVoidReturnForNonPerformance(returnId, principal.getUser(), note);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Return voided for non-performance — the funds remain with the seller.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * Stage 2c hardening — admin rules a seller forfeiture on a mandated return
     * the seller never accepted (REQUESTED, the seller never provided a return
     * address). Escrow is REFUNDED to the buyer AND the buyer keeps the item
     * (return → SELLER_FORFEITED) — the system's only punitive, non-zero-sum
     * terminal. The note is mandatory (mirrors the void lever): it records the
     * forfeiture judgment. The service enforces the two-route gate (willful
     * silence past the window, or an adjudicated contest) and re-validates the
     * window at action time.
     */
    @PostMapping("/disputes/{id}/return/{returnId}/keep-both")
    public String keepBothForSellerNonAcceptance(@PathVariable Long id,
                                                 @PathVariable Long returnId,
                                                 @AuthenticationPrincipal UserPrincipal principal,
                                                 @RequestParam(required = false) String note,
                                                 RedirectAttributes redirectAttributes) {
        try {
            returnService.adminKeepBothForSellerNonAcceptance(returnId, principal.getUser(), note);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Seller forfeiture ruled — the buyer has been refunded and keeps the item.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * Fee never-sent terminal — admin rules the seller forfeited by never
     * sending the return fee they owed (buyer refunded AND keeps the item, via
     * the never-sent route). The service enforces the full gate — fee-stall
     * report + derived seller-court + running clock elapsed — re-validated at
     * action time. Note mandatory.
     */
    @PostMapping("/disputes/{id}/return/{returnId}/fee-never-sent-forfeiture")
    public String ruleFeeNeverSentForfeiture(@PathVariable Long id,
                                             @PathVariable Long returnId,
                                             @AuthenticationPrincipal UserPrincipal principal,
                                             @RequestParam(required = false) String note,
                                             RedirectAttributes redirectAttributes) {
        try {
            returnService.adminRuleFeeNeverSentForfeiture(returnId, principal.getUser(), note);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Never-sent fee forfeiture ruled — the buyer has been refunded and keeps the item.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * Contested-fee terminal, Ruling A — admin rules the contested return fee
     * SETTLED. Opens the fee gate as a buyer confirm would (service sets
     * feeConfirmedAt + the settled-by-admin audit pair). Note mandatory.
     */
    @PostMapping("/disputes/{id}/return/{returnId}/settle-fee")
    public String settleFee(@PathVariable Long id,
                            @PathVariable Long returnId,
                            @AuthenticationPrincipal UserPrincipal principal,
                            @RequestParam(required = false) String note,
                            RedirectAttributes redirectAttributes) {
        try {
            returnService.adminSettleFee(returnId, principal.getUser(), note);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Fee ruled settled — the buyer can now ship the item back.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * Contested-fee terminal, Ruling B — admin rules the seller DEFAULTED on
     * the return fee: SELLER_FORFEITED via the fee route (buyer refunded and
     * keeps the item). Evidence-gated in the service (FEE_TRANSFER_PROOF must
     * exist). Note mandatory.
     */
    @PostMapping("/disputes/{id}/return/{returnId}/fee-forfeiture")
    public String ruleFeeForfeiture(@PathVariable Long id,
                                    @PathVariable Long returnId,
                                    @AuthenticationPrincipal UserPrincipal principal,
                                    @RequestParam(required = false) String note,
                                    RedirectAttributes redirectAttributes) {
        try {
            returnService.adminRuleFeeForfeiture(returnId, principal.getUser(), note);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Fee forfeiture ruled — the buyer has been refunded and keeps the item.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * Contested-fee terminal — admin issues the final fee notice: orders the
     * seller to settle the contested fee within the cure window, consequence
     * named. Forfeiture is gated on this notice existing and elapsing uncured.
     */
    @PostMapping("/disputes/{id}/return/{returnId}/fee-cure-notice")
    public String issueFeeCureNotice(@PathVariable Long id,
                                     @PathVariable Long returnId,
                                     @AuthenticationPrincipal UserPrincipal principal,
                                     @RequestParam(required = false) String note,
                                     RedirectAttributes redirectAttributes) {
        try {
            returnService.adminIssueFeeCureNotice(returnId, principal.getUser(), note);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Final fee notice issued — the seller has a cure window to settle before a "
                            + "forfeiture can be ruled.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * Stage 2c — admin places a reverse-logistics delivery hold on an IN_TRANSIT
     * mandated return (blocks force-complete while the returned item may still be
     * in transit). The return-leg analogue of the dispute defer endpoint; the
     * datetime-local field is parsed WAT→Instant exactly as deferDispute does. A
     * blank field takes the service's default horizon.
     */
    @PostMapping("/disputes/{id}/return/{returnId}/hold")
    public String holdReturn(@PathVariable Long id,
                             @PathVariable Long returnId,
                             @AuthenticationPrincipal UserPrincipal principal,
                             @RequestParam(required = false) String holdUntil,
                             RedirectAttributes redirectAttributes) {
        try {
            Instant until = null;
            if (holdUntil != null && !holdUntil.isBlank()) {
                until = LocalDateTime.parse(holdUntil.trim()).atZone(WAT).toInstant();
            }
            returnService.adminHoldReturn(returnId, principal.getUser(), until);
            redirectAttributes.addFlashAttribute("successMessage",
                    "Return placed on a delivery hold — force-complete is paused until the hold "
                            + "is lifted.");
        } catch (DateTimeParseException ex) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "That hold-until date/time could not be read.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * Stage 2c — admin lifts a delivery hold, making force-complete reachable
     * again and restarting the seller's cure window fresh (if a seller-won't-
     * confirm report exists). The return-leg analogue of the dispute resume
     * endpoint.
     */
    @PostMapping("/disputes/{id}/return/{returnId}/lift-hold")
    public String liftReturnHold(@PathVariable Long id,
                                 @PathVariable Long returnId,
                                 @AuthenticationPrincipal UserPrincipal principal,
                                 RedirectAttributes redirectAttributes) {
        try {
            returnService.liftReturnHold(returnId, principal.getUser());
            redirectAttributes.addFlashAttribute("successMessage",
                    "Delivery hold lifted — the seller's cure window has restarted.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * #16b — admin re-opens a RESOLVED dispute for re-judgment after the seller
     * reported the returned item was wrong. RESOLVED → UNDER_REVIEW; the buyer
     * is prompted to respond, and re-resolution holds until they do.
     */
    @PostMapping("/disputes/{id}/reopen-rejudgment")
    public String reopenForReJudgment(@PathVariable Long id,
                                      @AuthenticationPrincipal UserPrincipal principal,
                                      RedirectAttributes redirectAttributes) {
        try {
            disputeService.reopenForReJudgment(id, principal.getUser());
            redirectAttributes.addFlashAttribute("successMessage",
                    "Dispute ID: " + id + " re-opened for re-judgment. The buyer has been asked to "
                            + "respond to the wrong-item report.");
        } catch (EntityValidationException | InvalidStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage", ex.getMessage());
        }
        return "redirect:/admin/disputes/" + id;
    }

    /**
     * Proof-upload: admin views one evidence file on this dispute's return.
     * The dispute is fetched first (admin authorization via fetchForViewer),
     * then EvidenceService re-checks that the evidence belongs to the
     * dispute's transaction and generates a fresh time-limited Cloudinary
     * link (~10 min). Nothing is persisted; no URL appears in templates.
     */
    @GetMapping("/disputes/{id}/evidence/{evidenceId}")
    public String viewReturnEvidence(@PathVariable Long id,
                                     @PathVariable Long evidenceId,
                                     @AuthenticationPrincipal UserPrincipal principal,
                                     RedirectAttributes redirectAttributes) {
        try {
            Dispute dispute = disputeService.fetchForViewer(id, principal.getUser());
            return "redirect:" + evidenceService.timedViewUrlFor(
                    evidenceId, dispute.getTransaction().getId(), principal.getUser());
        } catch (EntityValidationException | IllegalStateException ex) {
            redirectAttributes.addFlashAttribute("errorMessage",
                    "That evidence file could not be opened.");
            return "redirect:/admin/disputes/" + id;
        }
    }
}