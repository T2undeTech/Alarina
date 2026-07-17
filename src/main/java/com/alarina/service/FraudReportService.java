package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.FraudReport;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.FraudCategory;
import com.alarina.model.enums.FraudReportStatus;
import com.alarina.repository.FraudReportRepository;
import com.alarina.repository.TransactionRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Fraud reports: one party reporting the other for deliberate deception.
 *
 * <p>Design decisions worth keeping in view:
 * <ul>
 *   <li><b>Any transaction status, including INITIATED.</b> The party gate is
 *       simply "is the reporter the buyer or the seller on this row". No
 *       ACCEPTED requirement: a seller can solicit off-platform payment the
 *       moment they are invited, before any escrow exists.</li>
 *   <li><b>The reported user is NOT notified at filing.</b> A report lands no
 *       automatic consequence — it is pure admin signal — so no notification is
 *       owed. Telling them would tip off a fraudster mid-investigation and
 *       expose the reporter to retaliation. If an admin then acts, the
 *       moderation levers notify through their own machinery: consequence and
 *       notification stay paired, at the point the consequence lands.</li>
 *   <li><b>The reporter's visible status is neutral at the terminal.</b> They
 *       learn their report was reviewed and closed — never whether the other
 *       party was moderated. That outcome is the reported user's business.</li>
 * </ul>
 */
@Service
public class FraudReportService {

    private final FraudReportRepository fraudReportRepository;
    private final TransactionRepository transactionRepository;
    private final NotificationService notificationService;

    public FraudReportService(FraudReportRepository fraudReportRepository,
                              TransactionRepository transactionRepository,
                              NotificationService notificationService) {
        this.fraudReportRepository = fraudReportRepository;
        this.transactionRepository = transactionRepository;
        this.notificationService = notificationService;
    }

    // ── Filing (reporter side) ────────────────────────────────────────────

    /**
     * File a fraud report against the counterparty on a transaction.
     * Deliberately notifies ONLY the reporter — see the class note.
     */
    @Transactional
    public FraudReport fileReport(Long txId, User reporter,
                                  FraudCategory category, String details) {
        Transaction tx = transactionRepository.findById(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "Transaction not found: " + txId));

        // Party gate: buyer or seller on this row. No status requirement.
        // Throws AccessDenied if they are neither - a different failure from
        // "already reported", so it stays its own check.
        User reported = counterpartyFor(tx, reporter);

        // Eligibility (already-reported) shares ONE predicate with canRepor'ts
        // read-only check below, so the button's visibility and the write-guard
        // cannot drift apart. A non-null reason means blocked.
        String blockReason = reportBlockReason(tx, reporter);
        if (blockReason != null) {
            throw new InvalidStateException(blockReason);
        }

        if (category == null) {
            throw new EntityValidationException("Please choose what kind of fraud this is.");
        }
        if (details == null || details.isBlank()) {
            throw new EntityValidationException(
                    "Please describe what happened.");
        }

        FraudReport report = new FraudReport();
        report.setTransaction(tx);
        report.setReporter(reporter);
        report.setReported(reported);
        report.setCategory(category);
        report.setDetails(details.trim());
        report.setStatus(FraudReportStatus.OPEN);
        FraudReport saved = fraudReportRepository.save(report);

        // Reporter only. The reported user is deliberately not told.
        notificationService.createInAppNotification(reporter,
                "Your report has been received",
                "Thank you. An administrator will review your report about transaction \""
                        + tx.getItemTitle() + "\" (Transaction ID: " + tx.getId() + "). "
                        + "We will not tell the other party that you reported them.");

        return saved;
    }

    /**
     * Whether this user may file a report on this transaction right now — a
     * party to it, and they have not already reported it. Reuses the SAME
     * predicate fileReport enforces, so the "Report" button shows exactly when
     * the write would succeed. Not a party → false (not an error: the button
     * simply doesn't show).
     */
    @Transactional(readOnly = true)
    public boolean canReport(Long txId, User user) {
        Transaction tx = transactionRepository.findById(txId).orElse(null);
        if (tx == null) {
            return false;
        }
        try {
            counterpartyFor(tx, user);
        } catch (AccessDeniedException notAParty) {
            return false;
        }
        return reportBlockReason(tx, user) == null;
    }

    /**
     * Why this reporter cannot file on this transaction, or null if they can.
     * The SINGLE source of truth for report eligibility: fileReport throws on a
     * non-null reason, canReport returns false on one, so the write-guard and
     * the button's visibility cannot drift. Party membership is checked
     * separately by counterpartyFor (a different failure, different exception).
     *
     * <p>Deliberately imposes NO transaction-status condition — a report is
     * valid at any status, including INITIATED.
     */
    private String reportBlockReason(Transaction tx, User reporter) {
        if (fraudReportRepository.existsByTransactionAndReporter(tx, reporter)) {
            return "You have already reported this transaction. An administrator is "
                    + "reviewing it.";
        }
        return null;
    }

    /** This reporter's own report on a transaction, if they filed one. */
    @Transactional(readOnly = true)
    public Optional<FraudReport> myReportFor(Long txId, User reporter) {
        Transaction tx = transactionRepository.findById(txId).orElse(null);
        if (tx == null) {
            return Optional.empty();
        }
        return fraudReportRepository.findByTransactionAndReporter(tx, reporter);
    }

    // ── Admin side ────────────────────────────────────────────────────────

    /** The full queue, newest first. */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public List<FraudReport> allReports() {
        return fraudReportRepository.findAllByOrderByCreatedAtDesc();
    }

    /** One report in full (EntityGraph-fetched), for the admin detail view. */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public FraudReport findById(Long reportId) {
        return load(reportId);
    }

    /**
     * Reports filed AGAINST a user — the list that sits beside the Manage panel
     * on the User Management page, so the admin sees the reports where the
     * levers are.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional(readOnly = true)
    public List<FraudReport> reportsAgainst(User user) {
        return fraudReportRepository.findByReportedOrderByCreatedAtDesc(user);
    }

    /** How many reports have been filed against this user. */
    @Transactional(readOnly = true)
    public long countAgainst(User user) {
        return fraudReportRepository.countByReported(user);
    }

    /** How many reports are still open (OPEN or UNDER_REVIEW) — the dashboard tile. */
    @Transactional(readOnly = true)
    public long openReportCount() {
        return fraudReportRepository.countByStatusIn(
                java.util.EnumSet.of(FraudReportStatus.OPEN, FraudReportStatus.UNDER_REVIEW));
    }

    /** How many reports this user has filed — spots a serial false-reporter. */
    @Transactional(readOnly = true)
    public long countFiledBy(User user) {
        return fraudReportRepository.countByReporter(user);
    }

    /** Admin picks up a report. */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public FraudReport takeUnderReview(Long reportId) {
        FraudReport report = load(reportId);
        if (report.getStatus() != FraudReportStatus.OPEN) {
            throw new InvalidStateException(
                    "Only an open report can be taken under review. Current: "
                            + report.getStatus());
        }
        report.setStatus(FraudReportStatus.UNDER_REVIEW);
        return fraudReportRepository.save(report);
    }

    /**
     * Admin closes a report. The status is deliberately neutral — CLOSED says
     * nothing about whether the reported user was moderated. Any action the
     * admin took is notified to the reported user through the moderation levers,
     * not through this. The internal note is admin-only and never surfaced to
     * either party.
     */
    @PreAuthorize("hasRole('ADMIN')")
    @Transactional
    public FraudReport closeReport(Long reportId, User admin, String adminNote) {
        FraudReport report = load(reportId);
        if (report.getStatus() == FraudReportStatus.CLOSED) {
            throw new InvalidStateException("This report is already closed.");
        }
        report.setStatus(FraudReportStatus.CLOSED);
        report.setClosedBy(admin);
        report.setClosedAt(Instant.now());
        if (adminNote != null && !adminNote.isBlank()) {
            report.setAdminNote(adminNote.trim());
        }
        FraudReport saved = fraudReportRepository.save(report);

        // The reporter is told their report was reviewed - nothing more.
        notificationService.createInAppNotification(report.getReporter(),
                "Your report has been reviewed",
                "An administrator has reviewed and closed your report about transaction \""
                        + report.getTransaction().getItemTitle() + "\" (Transaction ID: "
                        + report.getTransaction().getId() + "). Thank you for helping keep "
                        + "Alarina safe.");

        return saved;
    }

    // ── Internals ─────────────────────────────────────────────────────────

    /**
     * The other party on this transaction, or AccessDenied if the user is
     * neither. This IS the party gate — no transaction-status condition, by
     * design.
     */
    private User counterpartyFor(Transaction tx, User user) {
        if (tx.getBuyer().getId().equals(user.getId())) {
            return tx.getSeller();
        }
        if (tx.getSeller().getId().equals(user.getId())) {
            return tx.getBuyer();
        }
        throw new AccessDeniedException(
                "Only the buyer or seller on a transaction can report it.");
    }

    private FraudReport load(Long reportId) {
        return fraudReportRepository.findById(reportId)
                .orElseThrow(() -> new EntityValidationException(
                        "Report not found: " + reportId));
    }
}