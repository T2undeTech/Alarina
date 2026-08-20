package com.alarina.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.alarina.controller.dto.FeeBreakdown;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class TransactionFeeServiceTest {

    private TransactionFeeService service;

    @BeforeEach
    void setUp() {
        // Calculation methods don't touch the database, so UserRepository
        // can be null for this test. Soft-block counter methods are tested
        // separately via integration tests later.
        service = new TransactionFeeService(null, null);
    }

    @Test
    @DisplayName("Total fee on a NGN 10,000 transaction is 200.00")
    void totalFee_10000() {
        BigDecimal fee = service.calculateTotalFee(new BigDecimal("10000.00"));
        assertEquals(0, new BigDecimal("200.00").compareTo(fee),
                "expected 200.00 but got " + fee);
    }

    @Test
    @DisplayName("Buyer fee on a NGN 10,000 transaction is 100.00")
    void buyerFee_10000() {
        BigDecimal fee = service.calculateBuyerFee(new BigDecimal("10000.00"));
        assertEquals(0, new BigDecimal("100.00").compareTo(fee),
                "expected 100.00 but got " + fee);
    }

    @Test
    @DisplayName("Seller fee on a NGN 10,000 transaction is 100.00")
    void sellerFee_10000() {
        BigDecimal fee = service.calculateSellerFee(new BigDecimal("10000.00"));
        assertEquals(0, new BigDecimal("100.00").compareTo(fee),
                "expected 100.00 but got " + fee);
    }

    @Test
    @DisplayName("Buyer fee + seller fee always equals total fee (10,000)")
    void feesReconcile_10000() {
        BigDecimal amount = new BigDecimal("10000.00");
        BigDecimal buyer = service.calculateBuyerFee(amount);
        BigDecimal seller = service.calculateSellerFee(amount);
        BigDecimal total = service.calculateTotalFee(amount);
        assertEquals(0, total.compareTo(buyer.add(seller)),
                "buyer + seller must equal total; got buyer=" + buyer
                        + " seller=" + seller + " total=" + total);
    }

    @Test
    @DisplayName("Buyer fee + seller fee always equals total fee (odd-kobo case: 5,002.50)")
    void feesReconcile_oddKobo() {
        BigDecimal amount = new BigDecimal("5002.50");
        BigDecimal buyer = service.calculateBuyerFee(amount);
        BigDecimal seller = service.calculateSellerFee(amount);
        BigDecimal total = service.calculateTotalFee(amount);
        assertEquals(0, total.compareTo(buyer.add(seller)),
                "buyer + seller must equal total even in odd-kobo cases; got buyer="
                        + buyer + " seller=" + seller + " total=" + total);
    }

    @Test
    @DisplayName("Total fee on minimum NGN 5,000 transaction is 100.00")
    void totalFee_minimum() {
        BigDecimal fee = service.calculateTotalFee(new BigDecimal("5000.00"));
        assertEquals(0, new BigDecimal("100.00").compareTo(fee),
                "expected 100.00 but got " + fee);
    }

    @Test
    @DisplayName("Breakdown for NGN 10,000 has correct buyer payment and seller receipt")
    void breakdownStructure() {
        FeeBreakdown breakdown = service.computeBreakdown(new BigDecimal("10000.00"));
        assertEquals(0, new BigDecimal("10000.00").compareTo(breakdown.transactionAmount()));
        assertEquals(0, new BigDecimal("100.00").compareTo(breakdown.buyerFee()));
        assertEquals(0, new BigDecimal("100.00").compareTo(breakdown.sellerFee()));
        assertEquals(0, new BigDecimal("200.00").compareTo(breakdown.totalFee()));
        assertEquals(0, new BigDecimal("10100.00").compareTo(breakdown.buyerTotalPayment()),
                "buyer pays amount + buyer fee");
        assertEquals(0, new BigDecimal("9900.00").compareTo(breakdown.sellerNetReceipt()),
                "seller receives amount - seller fee");
    }

    @Test
    @DisplayName("Breakdown is internally consistent: buyer payment - seller receipt = total fee")
    void breakdownInternalConsistency() {
        FeeBreakdown breakdown = service.computeBreakdown(new BigDecimal("25000.00"));
        BigDecimal platformTake = breakdown.buyerTotalPayment()
                .subtract(breakdown.sellerNetReceipt());
        assertTrue(platformTake.compareTo(breakdown.totalFee()) == 0,
                "platform's take (buyer payment - seller receipt) must equal total fee; got "
                        + platformTake + " vs " + breakdown.totalFee());
    }

    // ══════════════════════════════════════════════════════════════════════
    // Batch 2 — boundary amounts, odd-kobo rounding, reconciliation at limits
    // ══════════════════════════════════════════════════════════════════════

    // ── Group A: behaviour at the smallest and largest allowed amounts ──

    @Test
    @DisplayName("Smallest allowed amount (NGN 5,000): total 100.00, each side 50.00")
    void totalFee_atMinimum_5000() {
        BigDecimal amount = new BigDecimal("5000.00");
        assertEquals(0, new BigDecimal("100.00").compareTo(service.calculateTotalFee(amount)),
                "total fee at the NGN 5,000 minimum must be 100.00");
        assertEquals(0, new BigDecimal("50.00").compareTo(service.calculateBuyerFee(amount)),
                "buyer fee at the minimum must be 50.00");
        assertEquals(0, new BigDecimal("50.00").compareTo(service.calculateSellerFee(amount)),
                "seller fee at the minimum must be 50.00");
    }

    @Test
    @DisplayName("Smallest allowed amount (NGN 5,000): buyer pays 5,050.00, seller receives 4,950.00")
    void breakdown_atMinimum_5000() {
        FeeBreakdown b = service.computeBreakdown(new BigDecimal("5000.00"));
        assertEquals(0, new BigDecimal("5050.00").compareTo(b.buyerTotalPayment()),
                "buyer pays amount + buyer fee = 5,050.00");
        assertEquals(0, new BigDecimal("4950.00").compareTo(b.sellerNetReceipt()),
                "seller receives amount - seller fee = 4,950.00");
    }

    @Test
    @DisplayName("Largest allowed amount (NGN 50,000,000): total 1,000,000.00, each side 500,000.00")
    void totalFee_atMaximum_50Million() {
        BigDecimal amount = new BigDecimal("50000000.00");
        assertEquals(0, new BigDecimal("1000000.00").compareTo(service.calculateTotalFee(amount)),
                "total fee at the NGN 50,000,000 maximum must be 1,000,000.00");
        assertEquals(0, new BigDecimal("500000.00").compareTo(service.calculateBuyerFee(amount)),
                "buyer fee at the maximum must be 500,000.00");
        assertEquals(0, new BigDecimal("500000.00").compareTo(service.calculateSellerFee(amount)),
                "seller fee at the maximum must be 500,000.00");
    }

    @Test
    @DisplayName("Largest allowed amount (NGN 50,000,000): buyer pays 50,500,000.00, seller receives 49,500,000.00")
    void breakdown_atMaximum_50Million() {
        FeeBreakdown b = service.computeBreakdown(new BigDecimal("50000000.00"));
        assertEquals(0, new BigDecimal("50500000.00").compareTo(b.buyerTotalPayment()),
                "buyer pays amount + buyer fee = 50,500,000.00");
        assertEquals(0, new BigDecimal("49500000.00").compareTo(b.sellerNetReceipt()),
                "seller receives amount - seller fee = 49,500,000.00");
    }

    // ── Group B: odd-kobo cases — the leftover kobo goes to the seller ──

    @Test
    @DisplayName("Odd-kobo case (NGN 12,500.50): total 250.01 splits as buyer 125.00 + seller 125.01")
    void oddKobo_12500_50_leftoverKoboGoesToSeller() {
        BigDecimal amount = new BigDecimal("12500.50");
        assertEquals(0, new BigDecimal("250.01").compareTo(service.calculateTotalFee(amount)),
                "total fee must be 250.01");
        assertEquals(0, new BigDecimal("125.00").compareTo(service.calculateBuyerFee(amount)),
                "buyer fee must be 125.00 (the half rounds to even)");
        assertEquals(0, new BigDecimal("125.01").compareTo(service.calculateSellerFee(amount)),
                "seller fee must be 125.01 (total minus buyer keeps the leftover kobo on the seller)");
    }

    @Test
    @DisplayName("Odd-kobo case (NGN 5,002.50): total 100.05 splits as buyer 50.02 + seller 50.03")
    void oddKobo_5002_50_exactSplit() {
        BigDecimal amount = new BigDecimal("5002.50");
        assertEquals(0, new BigDecimal("100.05").compareTo(service.calculateTotalFee(amount)),
                "total fee must be 100.05");
        assertEquals(0, new BigDecimal("50.02").compareTo(service.calculateBuyerFee(amount)),
                "buyer fee must be 50.02");
        assertEquals(0, new BigDecimal("50.03").compareTo(service.calculateSellerFee(amount)),
                "seller fee must be 50.03 (leftover kobo on the seller)");
    }

    // ── Group C: the money always reconciles, even at the extremes ──

    @Test
    @DisplayName("Reconciliation at the minimum (NGN 5,000): buyer fee + seller fee = total fee")
    void reconcile_atMinimum() {
        BigDecimal amount = new BigDecimal("5000.00");
        BigDecimal buyer = service.calculateBuyerFee(amount);
        BigDecimal seller = service.calculateSellerFee(amount);
        BigDecimal total = service.calculateTotalFee(amount);
        assertEquals(0, total.compareTo(buyer.add(seller)),
                "buyer + seller must equal total at the minimum; got buyer=" + buyer
                        + " seller=" + seller + " total=" + total);
    }

    @Test
    @DisplayName("Reconciliation at the maximum (NGN 50,000,000): buyer fee + seller fee = total fee")
    void reconcile_atMaximum() {
        BigDecimal amount = new BigDecimal("50000000.00");
        BigDecimal buyer = service.calculateBuyerFee(amount);
        BigDecimal seller = service.calculateSellerFee(amount);
        BigDecimal total = service.calculateTotalFee(amount);
        assertEquals(0, total.compareTo(buyer.add(seller)),
                "buyer + seller must equal total at the maximum; got buyer=" + buyer
                        + " seller=" + seller + " total=" + total);
    }

    @Test
    @DisplayName("Platform take at the maximum: buyer payment - seller receipt = total fee")
    void platformTake_atMaximum() {
        FeeBreakdown b = service.computeBreakdown(new BigDecimal("50000000.00"));
        BigDecimal platformTake = b.buyerTotalPayment().subtract(b.sellerNetReceipt());
        assertEquals(0, platformTake.compareTo(b.totalFee()),
                "platform take (buyer payment - seller receipt) must equal total fee at the maximum; got "
                        + platformTake + " vs " + b.totalFee());
    }
}