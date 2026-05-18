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
}