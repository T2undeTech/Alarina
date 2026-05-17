package com.alarina.service;

import com.alarina.config.EscrowConstants;
import com.alarina.controller.dto.FeeBreakdown;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.User;
import com.alarina.repository.UserRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owns fee math (calculations + breakdown) and soft-block counter state.
 *
 * <p>The 2% platform fee is split 50/50 between buyer and seller. To avoid
 * rounding drift, the seller's fee is computed as total minus buyer —
 * preserving the invariant {@code buyerFee + sellerFee == totalFee} even
 * when the half doesn't divide cleanly into kobo.</p>
 *
 * <p>Persisting individual TransactionFee rows is intentionally deferred to
 * EscrowEngineService (4.3h), which is the natural place for it — fees
 * are recorded when escrow releases funds, not when a transaction is
 * first proposed.</p>
 */
@Service
public class TransactionFeeService {

    private static final Logger log = LoggerFactory.getLogger(TransactionFeeService.class);

    private static final BigDecimal TWO = new BigDecimal("2");

    private final UserRepository userRepository;

    public TransactionFeeService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    // ── Fee calculations (pure functions, no DB) ────────────────────────

    /**
     * The total platform fee for a transaction.
     * Example: amount=10000 -> totalFee=200.00
     */
    public BigDecimal calculateTotalFee(BigDecimal txAmount) {
        return txAmount.multiply(EscrowConstants.ESCROW_FEE_RATE)
                .setScale(2, RoundingMode.HALF_EVEN);
    }

    /**
     * The buyer's half of the platform fee.
     * Example: amount=10000 -> buyerFee=100.00
     */
    public BigDecimal calculateBuyerFee(BigDecimal txAmount) {
        return txAmount.multiply(EscrowConstants.ESCROW_FEE_RATE)
                .divide(TWO, 2, RoundingMode.HALF_EVEN);
    }

    /**
     * The seller's half of the platform fee. Computed as total minus
     * buyer's share so the sum is always exactly the total fee, with
     * no rounding drift in odd-kobo cases.
     */
    public BigDecimal calculateSellerFee(BigDecimal txAmount) {
        return calculateTotalFee(txAmount).subtract(calculateBuyerFee(txAmount));
    }

    /**
     * Full money breakdown for a transaction.
     */
    public FeeBreakdown computeBreakdown(BigDecimal txAmount) {
        BigDecimal totalFee = calculateTotalFee(txAmount);
        BigDecimal buyerFee = calculateBuyerFee(txAmount);
        BigDecimal sellerFee = totalFee.subtract(buyerFee);
        BigDecimal buyerTotalPayment = txAmount.add(buyerFee);
        BigDecimal sellerNetReceipt = txAmount.subtract(sellerFee);
        return new FeeBreakdown(
                txAmount, buyerFee, sellerFee, totalFee,
                buyerTotalPayment, sellerNetReceipt);
    }

    // ── Soft-block counter management ───────────────────────────────────

    /**
     * Increment a user's unpaid-fee count by 1. When this counter reaches
     * SOFT_BLOCK_THRESHOLD, TransactionValidationService starts refusing
     * new transactions for this user.
     */
    @Transactional
    public User markFeeUnpaid(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + userId));
        int previous = user.getUnpaidFeeCount();
        user.setUnpaidFeeCount(previous + 1);
        User saved = userRepository.save(user);
        log.info("Incremented unpaid fee count for userId={}: {} -> {}",
                userId, previous, saved.getUnpaidFeeCount());
        return saved;
    }

    /**
     * Decrement a user's unpaid-fee count by 1. Floor at zero so a stuck
     * counter can never go negative through repeated mark-paid calls.
     */
    @Transactional
    public User markFeePaid(Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + userId));
        int previous = user.getUnpaidFeeCount();
        if (previous <= 0) {
            log.warn("markFeePaid called on userId={} with count=0; no-op", userId);
            return user;
        }
        user.setUnpaidFeeCount(previous - 1);
        User saved = userRepository.save(user);
        log.info("Decremented unpaid fee count for userId={}: {} -> {}",
                userId, previous, saved.getUnpaidFeeCount());
        return saved;
    }
}