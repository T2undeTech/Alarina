package com.alarina.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for {@link EscrowConstants}.
 *
 * <p>These tests verify the default values declared in the class and the
 * arithmetic for the platform fee model. They run in isolation — no Spring
 * context, no database — so they execute in well under a second and can be
 * run on every save.
 *
 * <p>The values verified here mirror the production defaults in
 * {@code application.properties}. If a future business decision changes a
 * rule (e.g. fee rate, min/max transaction), this test file is where the
 * change is first locked in: update the expected value, watch the test
 * fail, then update the source — the failure proves the constant matters.
 */
class EscrowConstantsTest {

    // ── 1 — Inspection window default ────────────────────────────────────

    @Test
    @DisplayName("Inspection window defaults to 48 hours")
    void inspectionWindowDefault_shouldBe48Hours() {
        assertEquals(48L, EscrowConstants.INSPECTION_WINDOW_HOURS,
                "Inspection window must be 48 hours");
    }

    // ── 1b — Delivery grace default ──────────────────────────────────────

    @Test
    @DisplayName("Delivery grace defaults to 72 hours, distinct from the inspection window")
    void deliveryGraceDefault_shouldBe72Hours() {
        // The two windows are separate: the delivery grace (pre-confirmation,
        // 72h) is when the buyer may confirm or dispute; the inspection window
        // (post-confirmation, 48h) is when they may request a return. Asserting
        // both together guards against the two being confused or collapsed.
        assertEquals(72L, EscrowConstants.DELIVERY_GRACE_HOURS,
                "Delivery grace must be 72 hours");
        assertEquals(48L, EscrowConstants.INSPECTION_WINDOW_HOURS,
                "Inspection window must remain 48 hours (distinct from the delivery grace)");
    }

    // ── 1c — Auto-completion warning window, and all three windows together ─

    @Test
    @DisplayName("Auto-completion warning defaults to 24 hours; all three windows are distinct (72 / 48 / 24)")
    void autoCompleteWarningDefault_andAllThreeWindows() {
        // The three lifecycle windows: the delivery grace (pre-confirmation, 72h),
        // the inspection window (post-confirmation, 48h), and the auto-completion
        // countdown that follows the grace-expiry warning (24h). Asserting all
        // three together guards against any two being confused or collapsed.
        assertEquals(24L, EscrowConstants.AUTO_COMPLETE_WARNING_HOURS,
                "Auto-completion warning countdown must be 24 hours");
        assertEquals(72L, EscrowConstants.DELIVERY_GRACE_HOURS,
                "Delivery grace must be 72 hours");
        assertEquals(48L, EscrowConstants.INSPECTION_WINDOW_HOURS,
                "Inspection window must be 48 hours");
    }

    // ── 2 — Fee rate is exactly 0.02 ─────────────────────────────────────

    @Test
    @DisplayName("Platform fee rate is exactly 2 percent (0.02)")
    void feeRate_shouldBeExactlyTwoPercent() {
        assertEquals(0, new BigDecimal("0.02").compareTo(EscrowConstants.ESCROW_FEE_RATE),
                "Platform fee rate must be exactly 0.02 (2 percent)");
    }

    // ── 3 — Total fee calculation on a realistic transaction ─────────────

    @Test
    @DisplayName("Total platform fee: 2% of NGN 185,000 equals NGN 3,700")
    void totalPlatformFee_shouldBe3700_onAgreedAmount185000() {
        BigDecimal agreedAmount = new BigDecimal("185000.00");
        BigDecimal totalFee = agreedAmount
                .multiply(EscrowConstants.ESCROW_FEE_RATE)
                .setScale(2, RoundingMode.HALF_UP);
        assertEquals(0, new BigDecimal("3700.00").compareTo(totalFee),
                "2% of NGN 185,000 must equal NGN 3,700.00 exactly");
    }

    // ── 4 — Each side pays half the total fee (50/50 split) ──────────────

    @Test
    @DisplayName("Buyer total: NGN 185,000 item + NGN 1,850 (half fee) = NGN 186,850")
    void buyerTotal_shouldEqualAgreedPlusHalfFee() {
        BigDecimal agreedAmount = new BigDecimal("185000.00");
        BigDecimal halfFeeRate = EscrowConstants.ESCROW_FEE_RATE
                .divide(new BigDecimal("2"), 10, RoundingMode.HALF_UP);
        BigDecimal buyerShareOfFee = agreedAmount
                .multiply(halfFeeRate)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal buyerTotal = agreedAmount.add(buyerShareOfFee);
        assertEquals(0, new BigDecimal("186850.00").compareTo(buyerTotal),
                "Buyer pays item + 1% (half of 2% total fee) = NGN 186,850.00");
    }

    // ── 5 — Minimum transaction amount ───────────────────────────────────

    @Test
    @DisplayName("Minimum transaction amount is NGN 5,000")
    void minimumTransactionAmount_shouldBe5000() {
        assertEquals(0, new BigDecimal("5000.00").compareTo(
                        EscrowConstants.MIN_TRANSACTION_AMOUNT),
                "Minimum transaction must be NGN 5,000");
    }

    // ── 6 — Maximum transaction amount ───────────────────────────────────

    @Test
    @DisplayName("Maximum transaction amount is NGN 50,000,000")
    void maximumTransactionAmount_shouldBe50Million() {
        assertEquals(0, new BigDecimal("50000000.00").compareTo(
                        EscrowConstants.MAX_TRANSACTION_AMOUNT),
                "Maximum transaction must be NGN 50,000,000");
    }

    // ── 7 — Soft block threshold default ─────────────────────────────────

    @Test
    @DisplayName("Soft block threshold defaults to 5 unpaid fees")
    void softBlockThreshold_shouldDefaultTo5() {
        assertEquals(5, EscrowConstants.SOFT_BLOCK_THRESHOLD,
                "Soft block threshold must be 5");
    }

    // ── 8 — Max negotiation rounds default ───────────────────────────────

    @Test
    @DisplayName("Max negotiation rounds default to 3")
    void maxNegotiationRounds_shouldDefaultTo3() {
        assertEquals(3, EscrowConstants.MAX_NEGOTIATION_ROUNDS,
                "Max negotiation rounds must be 3");
    }

    // ── 9 — Monitor interval is 30 minutes in milliseconds ──────────────

    @Test
    @DisplayName("Monitor interval equals 30 minutes (1,800,000 ms)")
    void monitorInterval_shouldBe30MinutesInMs() {
        assertEquals(1_800_000L, EscrowConstants.MONITOR_INTERVAL_MS,
                "Monitor interval must be exactly 30 minutes (1,800,000 ms)");

        // Sanity check the constant is positive — defensive programming
        // against accidental negative-number edits.
        assertTrue(EscrowConstants.MONITOR_INTERVAL_MS > 0,
                "Monitor interval must be positive");
    }
}