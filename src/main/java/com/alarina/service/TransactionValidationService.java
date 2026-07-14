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
 *
 * <p>Per-transaction fee isolation note (thesis §3.10.6, Position A):
 * the cross-transaction soft-block previously enforced here has been
 * removed. Fee status is now strictly scoped to its originating
 * transaction via the transaction_fees table (Section 4 build), so an
 * unresolved fee on one transaction must not block the creation of any
 * other transaction by the same user. The User.unpaidFeeCount field
 * becomes vestigial under this design — leave in place for now; a
 * follow-up cleanup can remove it if you want zero dead state.
 */
@Service
public class TransactionValidationService {

    /**
     * Amount must be present, have at most 2 decimal places (kobo
     * precision), and fall within the configured min/max range.
     */
    private final ModerationService moderationService;

    public TransactionValidationService(ModerationService moderationService) {
        this.moderationService = moderationService;
    }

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

    public void validateNotSelfTransaction(User buyer, User seller) {
        if (buyer.getId().equals(seller.getId())) {
            throw new EntityValidationException(
                    "Buyer and seller cannot be the same user");
        }
    }

    public void validateBothEnabled(User buyer, User seller) {
        if (!buyer.isEnabled()) {
            throw new InvalidStateException("Buyer account is disabled");
        }
        if (!seller.isEnabled()) {
            throw new InvalidStateException("Seller account is disabled");
        }
    }

    /**
     * Neither party may be under a current moderation block (restriction or
     * suspension) at transaction creation. The buyer can't start a transaction
     * while blocked; and a buyer can't invite a currently-blocked seller into
     * one, because that seller couldn't accept it — creating it would strand
     * the buyer in a dead-end. Uses the single shared predicate so this refusal
     * and the accept-time refusal can't drift. The buyer-facing seller message
     * names the seller's state so the buyer understands why.
     */
    public void validateNotBlocked(User buyer, User seller) {
        String buyerBlock = moderationService.currentlyBlockedReason(buyer);
        if (buyerBlock != null) {
            throw new InvalidStateException(
                    "You can't start a new transaction right now. " + buyerBlock);
        }
        String sellerBlock = moderationService.currentlyBlockedReason(seller);
        if (sellerBlock != null) {
            throw new InvalidStateException(
                    "This seller can't take on a new transaction right now, so it can't be "
                            + "created. " + sellerBlock);
        }
    }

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
     * Run every guard in sequence. The first failure throws.
     *
     * <p>The soft-block check on cross-transaction unpaid fees previously
     * included here was removed under Position A to align with the
     * per-transaction fee isolation principle of thesis §3.10.6.
     */
    public void validateAll(User buyer, User seller, BigDecimal amount) {
        validateNotBlocked(buyer, seller);
        validateAmount(amount);
        validateNotSelfTransaction(buyer, seller);
        validateBothEnabled(buyer, seller);
        validateBothKycVerified(buyer, seller);
    }
}