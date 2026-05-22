package com.alarina.service;

import com.alarina.config.EscrowConstants;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.FeeAgreement;
import com.alarina.model.entity.Transaction;
import com.alarina.repository.FeeAgreementRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Manages the pre-transaction fee disclosure and bilateral consent
 * workflow.
 *
 * <p>SHARED FEE MODEL:
 * <pre>
 *   totalFee  = agreedAmount × ESCROW_FEE_RATE  (2%)
 *   buyerFee  = totalFee / 2                     (paid upfront with agreedAmount)
 *   sellerFee = totalFee - buyerFee              (deducted from payout)
 *   sellerNet = agreedAmount - sellerFee         (what seller actually receives)
 * </pre>
 *
 * <p>Subtract-from-total for sellerFee (rather than another divide)
 * preserves the buyerFee + sellerFee == totalFee invariant when the
 * total has an odd-kobo remainder.
 */
@Service
public class FeeAgreementService {

    private static final Logger log = LoggerFactory.getLogger(FeeAgreementService.class);

    private static final String CURRENT_POLICY_VERSION = "v1.0";

    private final FeeAgreementRepository feeAgreementRepository;

    public FeeAgreementService(FeeAgreementRepository feeAgreementRepository) {
        this.feeAgreementRepository = feeAgreementRepository;
    }

    /**
     * Immutable preview record used by the live fee calculator API.
     */
    public record FeePreview(
            BigDecimal agreedAmount,
            BigDecimal buyerFee,
            BigDecimal sellerFee,
            BigDecimal buyerPays,
            BigDecimal sellerNet,
            BigDecimal totalFee
    ) {}

    // ── Fee math (pure functions — no DB access) ───────────────────────

    /**
     * Returns the fee breakdown for an arbitrary amount without saving
     * anything. Powers a future GET /api/transactions/calculate-fee
     * endpoint for live UI display.
     */
    public FeePreview calculateFeePreview(BigDecimal agreedAmount) {
        if (agreedAmount == null || agreedAmount.signum() <= 0) {
            throw new EntityValidationException(
                    "Amount must be positive for fee calculation");
        }
        BigDecimal totalFee = agreedAmount
                .multiply(EscrowConstants.ESCROW_FEE_RATE)
                .setScale(2, RoundingMode.HALF_UP);
        BigDecimal buyerFee = totalFee.divide(
                BigDecimal.valueOf(2), 2, RoundingMode.HALF_UP);
        BigDecimal sellerFee = totalFee.subtract(buyerFee);
        BigDecimal buyerPays = agreedAmount.add(buyerFee);
        BigDecimal sellerNet = agreedAmount.subtract(sellerFee);
        return new FeePreview(agreedAmount, buyerFee, sellerFee,
                buyerPays, sellerNet, totalFee);
    }

    // ── Agreement lifecycle ────────────────────────────────────────────

    /**
     * Called from TransactionService.createTransaction immediately
     * after the Transaction row is saved. Records buyer consent
     * (implicit — they created the tx).
     */
    @Transactional(rollbackFor = Exception.class)
    public FeeAgreement createFeeAgreement(Transaction transaction) {
        if (feeAgreementRepository.existsByTransaction(transaction)) {
            throw new EntityValidationException(
                    "Fee agreement already exists for transaction " + transaction.getId());
        }

        FeePreview preview = calculateFeePreview(transaction.getAgreedAmount());

        FeeAgreement agreement = new FeeAgreement();
        agreement.setTransaction(transaction);
        agreement.setBuyerFee(preview.buyerFee());
        agreement.setSellerFee(preview.sellerFee());
        agreement.setSellerNetAmount(preview.sellerNet());
        agreement.setBuyerConsented(true);
        agreement.setBuyerConsentedAt(Instant.now());
        agreement.setSellerConsented(false);
        agreement.setPolicyVersion(CURRENT_POLICY_VERSION);
        FeeAgreement saved = feeAgreementRepository.save(agreement);

        log.info("Fee agreement created for tx={}: buyerFee={}, sellerFee={}, sellerNet={}",
                transaction.getId(), preview.buyerFee(), preview.sellerFee(), preview.sellerNet());
        return saved;
    }

    /**
     * Called from TransactionService.acceptTransaction when the seller
     * accepts. Marks seller consent and stamps the timestamp.
     */
    @Transactional(rollbackFor = Exception.class)
    public void recordSellerConsent(Transaction transaction) {
        java.util.Optional<FeeAgreement> opt =
                feeAgreementRepository.findByTransaction(transaction);
        if (opt.isEmpty()) {
            // Legacy transaction (created before Addendum 1) — silently skip.
            // The accept flow continues; nothing to record.
            log.info("No fee agreement found for tx={} — likely a legacy transaction; "
                    + "skipping seller consent record", transaction.getId());
            return;
        }
        FeeAgreement agreement = opt.get();
        if (agreement.isSellerConsented()) {
            log.info("Seller already consented to fee agreement for tx={} — no-op",
                    transaction.getId());
            return;
        }
        agreement.setSellerConsented(true);
        agreement.setSellerConsentedAt(Instant.now());
        feeAgreementRepository.save(agreement);
        log.info("Seller consented to fee agreement for tx={}", transaction.getId());
    }

    /**
     * Returns true iff both parties have explicitly consented. Used by
     * the fund-escrow flow to enforce the bilateral-consent gate.
     */
    @Transactional(readOnly = true)
    public boolean bothPartiesConsented(Transaction transaction) {
        return feeAgreementRepository.findByTransaction(transaction)
                .map(a -> a.isBuyerConsented() && a.isSellerConsented())
                .orElse(false);
    }

    /**
     * Loads the agreement for a transaction. Throws if missing.
     */
    @Transactional(readOnly = true)
    public FeeAgreement getForTransaction(Transaction transaction) {
        return feeAgreementRepository.findByTransaction(transaction)
                .orElseThrow(() -> new EntityValidationException(
                        "Fee agreement not found for transaction " + transaction.getId()));
    }

    /**
     * Optional lookup — returns empty rather than throwing. Useful for
     * services that handle pre-Addendum-1 legacy transactions (those
     * created before this code existed have no FeeAgreement row).
     */
    @Transactional(readOnly = true)
    public java.util.Optional<FeeAgreement> findForTransactionId(Long transactionId) {
        return feeAgreementRepository.findByTransactionId(transactionId);
    }
}