package com.alarina.repository;

import com.alarina.model.entity.FraudReport;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.FraudReportStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

/**
 * Data-access layer for {@link FraudReport}.
 */
@Repository
public interface FraudReportRepository extends JpaRepository<FraudReport, Long> {

    /**
     * Eager-fetch everything the admin detail page touches. closedBy MUST be
     * here: the page renders "closed by <name>" once a report is closed, and
     * with open-in-view=false a lazy proxy can't initialize at render time —
     * it throws a template-parsing error instead.
     */
    @Override
    @EntityGraph(attributePaths = {"transaction", "reporter", "reported", "closedBy"})
    Optional<FraudReport> findById(Long id);

    /** Whether this reporter has already reported this transaction (their one slot). */
    boolean existsByTransactionAndReporter(Transaction transaction, User reporter);

    /** This reporter's report on this transaction, if any — for showing them its status. */
    @EntityGraph(attributePaths = {"transaction", "reporter", "reported"})
    Optional<FraudReport> findByTransactionAndReporter(Transaction transaction, User reporter);

    /**
     * Reports AGAINST a user, newest first — the per-user list that sits beside
     * the Manage panel on the User Management page. This is the seam that closes
     * the report-to-lever loop: the admin sees the reports where the actions are.
     */
    @EntityGraph(attributePaths = {"transaction", "reporter", "reported"})
    List<FraudReport> findByReportedOrderByCreatedAtDesc(User reported);

    /** How many reports have been filed against a user (User Management summary). */
    long countByReported(User reported);

    /** Count reports across several statuses at once — the "open reports" tile. */
    long countByStatusIn(java.util.Collection<com.alarina.model.enums.FraudReportStatus> statuses);

    /** How many reports a user has FILED — lets an admin spot a serial false-reporter. */
    long countByReporter(User reporter);

    /** The admin queue: all reports in a given status, newest first. */
    @EntityGraph(attributePaths = {"transaction", "reporter", "reported"})
    List<FraudReport> findByStatusOrderByCreatedAtDesc(FraudReportStatus status);

    /** All reports, newest first — the full admin queue view. */
    @EntityGraph(attributePaths = {"transaction", "reporter", "reported"})
    List<FraudReport> findAllByOrderByCreatedAtDesc();
}