package com.alarina.service;

import com.alarina.config.EscrowConstants;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.User;
import com.alarina.model.enums.KycStatus;
import java.math.BigDecimal;
import org.springframework.stereotype.Service;

/**
 * Pure validation guards for transaction creation. No DB access — only
 * reads from already-loaded User entities and from EscrowConstants. Throws
 * EntityValidationException (-> 400) for data shape problems and
 * InvalidStateException (-> 409) for state-based refusals.
 */
@Service
public class TransactionValidationService {

    /**
     * Amount must be present, have at most 2 decimal places (kobo
     * precision), and fall within the configured min/max range.
     */
    public void validateAmount(BigDecimal amount) {
        if (amount == null) {
            throw new EntityValidationException("Amount is required");
        }
        if (amount.scale() > 2) {
            throw new EntityValidationException(
                    "Amount must have at most 2 decimal places");
        }
        if (amount.compareTo(EscrowConstants.MIN_TRANSACTION_AMOUNT) < 0) {
            throw new EntityValidationException(
                    "Amount must be at least NGN "
                            + EscrowConstants.MIN_TRANSACTION_AMOUNT);
        }
        if (amount.compareTo(EscrowConstants.MAX_TRANSACTION_AMOUNT) > 0) {
            throw new EntityValidationException(
                    "Amount must not exceed NGN "
                            + EscrowConstants.MAX_TRANSACTION_AMOUNT);
        }
    }

    /**
     * Buyer and seller must be distinct users. (This is enforced even
     * though we could in principle allow self-trade — it would have no
     * legitimate use case and would invite money-laundering / fee-evasion
     * patterns.)
     */
    public void validateNotSelfTransaction(User buyer, User seller) {
        if (buyer.getId().equals(seller.getId())) {
            throw new EntityValidationException(
                    "Buyer and seller cannot be the same user");
        }
    }

    /**
     * Both parties' accounts must be active (not erased, not admin-disabled).
     */
    public void validateBothEnabled(User buyer, User seller) {
        if (!buyer.isEnabled()) {
            throw new InvalidStateException("Buyer account is disabled");
        }
        if (!seller.isEnabled()) {
            throw new InvalidStateException("Seller account is disabled");
        }
    }

    /**
     * Both parties' KYC must be in VERIFIED state. Anonymous users
     * shouldn't be able to escrow money.
     */
    public void validateBothKycVerified(User buyer, User seller) {
        if (buyer.getKycStatus() != KycStatus.VERIFIED) {
            throw new InvalidStateException(
                    "Buyer KYC must be VERIFIED. Current: " + buyer.getKycStatus());
        }
        if (seller.getKycStatus() != KycStatus.VERIFIED) {
            throw new InvalidStateException(
                    "Seller KYC must be VERIFIED. Current: " + seller.getKycStatus());
        }
    }

    /**
     * A user is soft-blocked from initiating new transactions once they
     * accumulate too many unpaid fees. Resolving outstanding fees lowers
     * the count below the threshold.
     */
    public void validateNotSoftBlocked(User user) {
        if (user.getUnpaidFeeCount() >= EscrowConstants.SOFT_BLOCK_THRESHOLD) {
            throw new InvalidStateException(
                    "User is soft-blocked due to " + user.getUnpaidFeeCount()
                            + " unpaid fees (threshold: "
                            + EscrowConstants.SOFT_BLOCK_THRESHOLD
                            + "). Resolve outstanding fees before creating new transactions.");
        }
    }

    /**
     * Run every guard in sequence. The first failure throws.
     */
    public void validateAll(User buyer, User seller, BigDecimal amount) {
        validateAmount(amount);
        validateNotSelfTransaction(buyer, seller);
        validateBothEnabled(buyer, seller);
        validateBothKycVerified(buyer, seller);
        validateNotSoftBlocked(buyer);
        validateNotSoftBlocked(seller);
    }
}