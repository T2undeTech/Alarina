package com.alarina.config;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;


import java.math.BigDecimal;

/**
 * Central constants class for all Alarina business rule values.
 * Values are loaded from application.properties via @Value.
 *
 * All public fields are static so they can be referenced without injection:
 *     EscrowConstants.INSPECTION_WINDOW_HOURS
 *
 * Spring loads instance values via @Value, then @PostConstruct copies them
 * into the static fields. A separate validation step refuses to start the
 * app if any configured value is invalid (negative, zero, or min > max).
 */

@Component
public class EscrowConstants {

    // ── PRIVATE INSTANCE FIELDS (Spring injects values here) ────────────

    @Value("${alarina.escrow.inspection-window-hours:48}")
    private long inspectionWindowHoursValue;

    @Value("${alarina.escrow.delivery-grace-hours:72}")
    private long deliveryGraceHoursValue;

    @Value("${alarina.escrow.auto-complete-warning-hours:24}")
    private long autoCompleteWarningHoursValue;

    @Value("${alarina.escrow.fee-rate:0.02}")
    private BigDecimal escrowFeeRateValue;

    @Value("${alarina.fees.soft-block-threshold:5}")
    private int softBlockThresholdValue;

    @Value("${alarina.returns.max-negotiation-rounds:3}")
    private int maxNegotiationRoundsValue;

    @Value("${alarina.returns.seller-deadline-hours:48}")
    private long sellerDeadlineHoursValue;

    @Value("${alarina.transaction.min-amount:5000}")
    private BigDecimal minTransactionAmountValue;

    @Value("${alarina.transaction.max-amount:50000000}")
    private BigDecimal maxTransactionAmountValue;

    @Value("${alarina.cancellation.response-window-hours:24}")
    private long cancellationResponseWindowHoursValue;

    @Value("${alarina.returns.cure-window-hours:24}")
    private long returnCureWindowHoursValue;

    // ── PUBLIC STATIC CONSTANTS (referenced throughout the application) ──

    /**
     * Hours the post-confirmation inspection window runs. After the buyer
     * confirms receipt, the deal sits in DELIVERED (inspecting) for this long;
     * if no return is raised, the expiry monitor completes it and releases the
     * funds. Distinct from DELIVERY_GRACE_HOURS, the pre-confirmation window.
     */
    public static long INSPECTION_WINDOW_HOURS = 48L;

    /**
     * Hours of the pre-confirmation delivery grace. After the seller dispatches,
     * the buyer has this long to confirm receipt or raise a dispute; if they do
     * neither, the seller's report/dispute option opens. Distinct from
     * INSPECTION_WINDOW_HOURS, the post-confirmation window.
     */
    public static long DELIVERY_GRACE_HOURS = 72L;

    /**
     * Hours of the auto-completion countdown that begins when the delivery grace
     * lapses with neither party acting. When the grace ends the monitor warns both
     * parties and, for STANDARD_COURIER only, completes the transaction this many
     * hours later unless someone confirms or raises a dispute in the meantime.
     * LOCAL_DISPATCH is warned but never auto-completed; PICKUP has no grace.
     */
    public static long AUTO_COMPLETE_WARNING_HOURS = 24L;

    /** Total platform fee rate (split 50/50 — buyer pays half, seller pays half). */
    public static BigDecimal ESCROW_FEE_RATE = new BigDecimal("0.02");

    /** Minimum transaction amount in Nigerian Naira. */
    public static BigDecimal MIN_TRANSACTION_AMOUNT = new BigDecimal("5000.00");

    /** Maximum transaction amount in Nigerian Naira. */
    public static BigDecimal MAX_TRANSACTION_AMOUNT = new BigDecimal("50000000.00");

    /** Number of unpaid fees that triggers the soft new-transaction block. */
    public static int SOFT_BLOCK_THRESHOLD = 5;

    /** Maximum cost-negotiation rounds before auto-escalation to admin. */
    public static int MAX_NEGOTIATION_ROUNDS = 3;

    /** Hours before seller non-response triggers deadlock escalation. */
    public static long SELLER_DEADLINE_HOURS = 48L;

    /** Hours a cancellation request waits for a response before auto-decline. */
    public static long CANCELLATION_RESPONSE_WINDOW_HOURS = 24L;

    /**
     * Hours a party has to cure a reported non-performance on a mandated return
     * before an admin lever (void / force-complete) unlocks. The cure is the
     * curing state-transition (markShipped / confirmReceived), not a message.
     */
    public static long RETURN_CURE_WINDOW_HOURS = 24L;

    /** Default delivery-hold horizon for a reverse-logistics return hold (Stage 2c). */
    public static final long RETURN_HOLD_DEFAULT_HOURS = 48;

    /**
     * Grace period after a mandated return is created before the buyer may report
     * the seller never accepted it (Obs 11 follow-on). A short anti-spam guard,
     * not a policy knob — it gives the seller a minimum window to provide a return
     * address before the buyer can escalate, preventing instant reports the moment
     * a return is minted. Fixed (static final, no @Value): unlike the response
     * window, this isn't an operator-tunable business rule. Measured from
     * ReturnRequest.createdAt.
     */
    public static final long RETURN_REPORT_GRACE_MINUTES = 15;


    /** Scheduled monitor execution interval in milliseconds (30 minutes). */
    public static final long MONITOR_INTERVAL_MS = 1_800_000L;

    /**
     * Wrong delivery/return code guesses before the code locks (Algorithm 3.3,
     * MAX_WRONG_ATTEMPTS). Fixed (static final, no @Value): an anti-brute-force
     * security invariant from the design, not an operator-tunable business rule
     * - mirrors RETURN_REPORT_GRACE_MINUTES's rationale. A code authorizes a
     * money-releasing confirmation, so the ceiling shouldn't be casually raised.
     */
    public static final int MAX_WRONG_CODE_ATTEMPTS = 5;

    /** Tolerance for Paystack amount mismatch, in Nigerian Naira. */
    public static final BigDecimal AMOUNT_MISMATCH_TOLERANCE = new BigDecimal("1.00");

    // ── HARD CEILINGS USED BY THE STARTUP SANITY CHECK ──────────────────

    /** Absolute floor — no legitimate use case below this. */
    private static final BigDecimal ABSOLUTE_MIN_AMOUNT = new BigDecimal("100.00");

    /** Absolute ceiling — anything above must go through a code change + review. */
    private static final BigDecimal ABSOLUTE_MAX_AMOUNT = new BigDecimal("100000000.00");

    /** Fee rate must never exceed 10% — that would be predatory. */
    private static final BigDecimal MAX_REASONABLE_FEE_RATE = new BigDecimal("0.10");

    // ── COPY INJECTED VALUES INTO STATIC FIELDS AFTER SPRING INJECTION ──

    /**
     * Runs once after all @Value fields are injected. Validates the
     * configured values and copies them into the static fields. If any
     * value is invalid, throws — preventing the app from starting with
     * dangerous business rules.
     */
    @PostConstruct
    private void init() {
        validate();

        INSPECTION_WINDOW_HOURS = inspectionWindowHoursValue;
        DELIVERY_GRACE_HOURS    = deliveryGraceHoursValue;
        AUTO_COMPLETE_WARNING_HOURS = autoCompleteWarningHoursValue;
        ESCROW_FEE_RATE         = escrowFeeRateValue;
        SOFT_BLOCK_THRESHOLD    = softBlockThresholdValue;
        MAX_NEGOTIATION_ROUNDS  = maxNegotiationRoundsValue;
        SELLER_DEADLINE_HOURS   = sellerDeadlineHoursValue;
        MIN_TRANSACTION_AMOUNT  = minTransactionAmountValue;
        MAX_TRANSACTION_AMOUNT  = maxTransactionAmountValue;
        CANCELLATION_RESPONSE_WINDOW_HOURS = cancellationResponseWindowHoursValue;
        RETURN_CURE_WINDOW_HOURS           = returnCureWindowHoursValue;
    }

    /**
     * Refuses to start the app if any configured value is invalid.
     * This is a far stronger protection than 'final' — it catches typos,
     * accidental edits, and malicious config tampering at startup.
     */
    private void validate() {
        if (inspectionWindowHoursValue <= 0 || inspectionWindowHoursValue > 720) {
            throw new IllegalStateException(
                    "alarina.escrow.inspection-window-hours must be between 1 and 720 (got "
                            + inspectionWindowHoursValue + ")");
        }
        if (deliveryGraceHoursValue <= 0 || deliveryGraceHoursValue > 720) {
            throw new IllegalStateException(
                    "alarina.escrow.delivery-grace-hours must be between 1 and 720 (got "
                            + deliveryGraceHoursValue + ")");
        }
        if (autoCompleteWarningHoursValue <= 0 || autoCompleteWarningHoursValue > 720) {
            throw new IllegalStateException(
                    "alarina.escrow.auto-complete-warning-hours must be between 1 and 720 (got "
                            + autoCompleteWarningHoursValue + ")");
        }
        if (escrowFeeRateValue.signum() <= 0 || escrowFeeRateValue.compareTo(MAX_REASONABLE_FEE_RATE) > 0) {
            throw new IllegalStateException(
                    "alarina.escrow.fee-rate must be greater than 0 and at most 0.10 (got "
                            + escrowFeeRateValue + ")");
        }
        if (softBlockThresholdValue <= 0) {
            throw new IllegalStateException(
                    "alarina.fees.soft-block-threshold must be positive (got "
                            + softBlockThresholdValue + ")");
        }
        if (maxNegotiationRoundsValue <= 0) {
            throw new IllegalStateException(
                    "alarina.returns.max-negotiation-rounds must be positive (got "
                            + maxNegotiationRoundsValue + ")");
        }
        if (sellerDeadlineHoursValue <= 0 || sellerDeadlineHoursValue > 720) {
            throw new IllegalStateException(
                    "alarina.returns.seller-deadline-hours must be between 1 and 720 (got "
                            + sellerDeadlineHoursValue + ")");
        }
        if (cancellationResponseWindowHoursValue <= 0 || cancellationResponseWindowHoursValue > 720) {
            throw new IllegalStateException(
                    "alarina.cancellation.response-window-hours must be between 1 and 720 (got "
                            + cancellationResponseWindowHoursValue + ")");
        }
        if (returnCureWindowHoursValue <= 0 || returnCureWindowHoursValue > 720) {
            throw new IllegalStateException(
                    "alarina.returns.cure-window-hours must be between 1 and 720 (got "
                            + returnCureWindowHoursValue + ")");
        }
        if (minTransactionAmountValue.compareTo(ABSOLUTE_MIN_AMOUNT) < 0) {
            throw new IllegalStateException(
                    "alarina.transaction.min-amount must be at least " + ABSOLUTE_MIN_AMOUNT
                            + " NGN (got " + minTransactionAmountValue + ")");
        }
        if (maxTransactionAmountValue.compareTo(ABSOLUTE_MAX_AMOUNT) > 0) {
            throw new IllegalStateException(
                    "alarina.transaction.max-amount must not exceed " + ABSOLUTE_MAX_AMOUNT
                            + " NGN (got " + maxTransactionAmountValue + ")");
        }
        if (minTransactionAmountValue.compareTo(maxTransactionAmountValue) >= 0) {
            throw new IllegalStateException(
                    "alarina.transaction.min-amount (" + minTransactionAmountValue
                            + ") must be strictly less than max-amount ("
                            + maxTransactionAmountValue + ")");
        }
    }
}