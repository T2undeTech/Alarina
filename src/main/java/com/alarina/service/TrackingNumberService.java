package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.repository.ReturnLogisticsRepository;
import com.alarina.repository.TransactionRepository;
import java.util.Locale;
import org.springframework.stereotype.Service;

/**
 * The one place that owns courier-tracking-number rules, so the forward leg
 * (EscrowEngineService.confirmDispatch) and the return leg
 * (ReturnService.markShipped) enforce exactly the same thing and cannot drift:
 *
 * <ul>
 *   <li>normalise — trim then uppercase (so the app check and MySQL's
 *       case-insensitive collation agree);</li>
 *   <li>format — 10 to 20 letters or digits (real courier numbers are
 *       alphanumeric);</li>
 *   <li>global uniqueness — a number may appear on at most one shipment across
 *       BOTH pools (transactions and return_logistics).</li>
 * </ul>
 */
@Service
public class TrackingNumberService {

    private final TransactionRepository transactionRepository;
    private final ReturnLogisticsRepository returnLogisticsRepository;

    public TrackingNumberService(TransactionRepository transactionRepository,
                                 ReturnLogisticsRepository returnLogisticsRepository) {
        this.transactionRepository = transactionRepository;
        this.returnLogisticsRepository = returnLogisticsRepository;
    }

    /**
     * Trim then uppercase, so every comparison and every stored value agree.
     * Caller contract: {@code raw} is non-null and non-blank — both call sites
     * gate null/blank before calling, so this does not re-check.
     */
    public String normalise(String raw) {
        return raw.trim().toUpperCase(Locale.ROOT);
    }

    /** Throws unless the normalised value is 10-20 letters/digits. */
    public void validateFormat(String normalised) {
        if (normalised == null || !normalised.matches("^[A-Z0-9]{10,20}$")) {
            throw new EntityValidationException(
                    "A tracking number must be 10 to 20 letters or numbers.");
        }
    }

    /**
     * True if the normalised number is already used on any OTHER shipment, across
     * both pools. Each exclude-id is null-safe: a null id means "exclude nothing
     * on this side" (a brand-new record with no id yet), so we use the plain
     * exists check; a non-null id excludes that specific row (a retry/re-confirm
     * on the same record is not a clash with itself).
     *
     * @param normalised               the normalised tracking number
     * @param excludeTxId              transaction id to exclude, or null
     * @param excludeReturnLogisticsId return-logistics id to exclude, or null
     */
    public boolean isTakenAnywhere(String normalised,
                                   Long excludeTxId,
                                   Long excludeReturnLogisticsId) {
        boolean onTransaction = (excludeTxId == null)
                ? transactionRepository.existsByTrackingNumber(normalised)
                : transactionRepository.existsByTrackingNumberAndIdNot(normalised, excludeTxId);
        if (onTransaction) {
            return true;
        }
        boolean onReturn = (excludeReturnLogisticsId == null)
                ? returnLogisticsRepository.existsByTrackingNumber(normalised)
                : returnLogisticsRepository.existsByTrackingNumberAndIdNot(
                normalised, excludeReturnLogisticsId);
        return onReturn;
    }
}