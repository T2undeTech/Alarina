package com.alarina.service;

import com.alarina.config.EscrowConstants;
import com.alarina.controller.dto.DispatchRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.exception.InvalidStateException;
import com.alarina.model.entity.DeliveryConfirmation;
import com.alarina.model.entity.ManualDelivery;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import org.springframework.context.annotation.Lazy;
import org.springframework.transaction.annotation.Propagation;
import com.alarina.model.enums.LogisticsStatus;
import com.alarina.repository.DeliveryConfirmationRepository;
import com.alarina.repository.ManualDeliveryRepository;
import java.security.SecureRandom;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owns the Local Dispatch Mode logistics: carrier record-keeping and
 * delivery-code verification.
 *
 * <p>The delivery code is the anti-fraud bridge between the platform and
 * an informal local dispatch rider. The buyer reveals it only on
 * physically receiving the goods; the rider gives it back to the seller
 * (or the buyer enters it themselves) to confirm handover.
 */
@Service
public class ManualDeliveryService {

    private static final Logger log = LoggerFactory.getLogger(ManualDeliveryService.class);

    /** No I/O/0/1 — visually unambiguous when read aloud to a rider. */
    private static final String CODE_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final int CODE_LENGTH = 8;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final ManualDeliveryRepository manualDeliveryRepository;
    private final DeliveryConfirmationRepository deliveryConfirmationRepository;
    private final AuditService auditService;

    /**
     * Self-reference via @Lazy so calls to the REQUIRES_NEW method go
     * through Spring's transactional proxy. Required for the failure
     * counter to persist independently of the caller's transaction.
     */
    private final ManualDeliveryService self;

    public ManualDeliveryService(ManualDeliveryRepository manualDeliveryRepository,
                                 DeliveryConfirmationRepository deliveryConfirmationRepository,
                                 AuditService auditService,
                                 @Lazy ManualDeliveryService self) {
        this.manualDeliveryRepository = manualDeliveryRepository;
        this.deliveryConfirmationRepository = deliveryConfirmationRepository;
        this.auditService = auditService;
        this.self = self;
    }

    // ── Code generation ─────────────────────────────────────────────────

    /**
     * Generates an 8-character random code from an unambiguous alphabet.
     * SecureRandom guarantees the code is not predictable from previous
     * ones, which matters because codes are issued via in-app notifications
     * and a predictable next-code is a known phishing surface.
     */
    public String generateDeliveryCode() {
        StringBuilder code = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            code.append(CODE_ALPHABET.charAt(RANDOM.nextInt(CODE_ALPHABET.length())));
        }
        return code.toString();
    }

    // ── Dispatch-time row creation ──────────────────────────────────────

    /**
     * Creates the ManualDelivery row when a LOCAL_DISPATCH transaction
     * is dispatched. Validates the carrier details (which were optional
     * at the DTO layer because SELF_ARRANGED transactions don't supply
     * them).
     */
    @Transactional
    public ManualDelivery createDelivery(Transaction tx, DispatchRequest details) {
        if (details == null
                || isBlank(details.carrierName())
                || isBlank(details.carrierPhone())
                || isBlank(details.deliveryAddress())) {
            throw new EntityValidationException(
                    "Carrier name, carrier phone, and delivery address "
                            + "are required for LOCAL_DISPATCH transactions");
        }
        // Delivery cost is optional — the forward delivery fee is out-of-band and
        // descriptive only, not part of the escrow. Reject only a negative value.
        if (details.cost() != null && details.cost().signum() < 0) {
            throw new EntityValidationException("Delivery cost cannot be negative");
        }

        ManualDelivery delivery = new ManualDelivery();
        delivery.setTransaction(tx);
        delivery.setCarrierName(details.carrierName().trim());
        delivery.setCarrierPhone(details.carrierPhone().trim());
        delivery.setDeliveryAddress(details.deliveryAddress().trim());
        delivery.setCost(details.cost());
        delivery.setStatus(LogisticsStatus.IN_TRANSIT);
        delivery.setAssignedAt(Instant.now());
        ManualDelivery saved = manualDeliveryRepository.save(delivery);

        log.info("Manual delivery created: txId={}, deliveryId={}, carrier={}",
                tx.getId(), saved.getId(), saved.getCarrierName());
        return saved;
    }

    /**
     * Creates the DeliveryConfirmation row with a fresh delivery code.
     */
    @Transactional
    public DeliveryConfirmation createConfirmation(Transaction tx) {
        DeliveryConfirmation confirmation = new DeliveryConfirmation();
        confirmation.setTransaction(tx);
        confirmation.setDeliveryCode(generateDeliveryCode());
        // Independent second draw for the identity code (the rider's doorstep
        // identity check). Same generator, separate SecureRandom draw, so the
        // two codes differ. Never entered on the platform - display only.
        confirmation.setIdentityCode(generateDeliveryCode());
        confirmation.setConfirmed(false);
        confirmation.setFailedAttempts(0);
        DeliveryConfirmation saved = deliveryConfirmationRepository.save(confirmation);
        log.info("Delivery + identity codes issued: txId={}, confirmationId={}",
                tx.getId(), saved.getId());
        return saved;
    }

    // ── Confirmation lookup and verification ────────────────────────────

    @Transactional(readOnly = true)
    public DeliveryConfirmation getConfirmation(Long txId) {
        return deliveryConfirmationRepository.findByTransactionId(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "No delivery confirmation found for transaction " + txId));
    }


    /**
     * Increment the failed-attempts counter in its OWN transaction so
     * the value persists even when the calling transaction is rolled
     * back (which happens because verifyCode throws to signal rejection).
     * Without REQUIRES_NEW, every wrong-code attempt would silently
     * reset the counter to its pre-attempt value.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void incrementFailedAttempts(Long txId) {
        DeliveryConfirmation confirmation = deliveryConfirmationRepository.findByTransactionId(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "No delivery confirmation found for transaction " + txId));
        confirmation.setFailedAttempts(confirmation.getFailedAttempts() + 1);
        deliveryConfirmationRepository.save(confirmation);
        log.warn("Invalid delivery code attempt: txId={}, failedAttempts={}",
                txId, confirmation.getFailedAttempts());
    }



    /**
     * Verifies the buyer's submitted code against the stored code.
     * Wrong codes are not silent — failedAttempts is incremented and an
     * EntityValidationException is thrown.
     */
    @Transactional
    public DeliveryConfirmation verifyCode(Long txId, String submittedCode,
                                           User actor, String clientIp) {
        DeliveryConfirmation confirmation = deliveryConfirmationRepository.findByTransactionId(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "No delivery confirmation found for transaction " + txId));

        if (confirmation.isConfirmed()) {
            throw new InvalidStateException(
                    "Delivery has already been confirmed for transaction " + txId);
        }

        // Lockout: too many wrong guesses freezes the code. Read the committed
        // count from the row (never the audit log - it is best-effort). A blank
        // submission below is not a guess and is handled separately, so it does
        // not reach here as a counted attempt.
        int forwardFailures = confirmation.getFailedAttempts();
        if (forwardFailures >= EscrowConstants.MAX_WRONG_CODE_ATTEMPTS) {
            throw new InvalidStateException(
                    "Too many incorrect attempts. This code is locked - contact support.");
        }

        // Case-insensitive match — codes are aural between buyer and rider
        if (submittedCode == null
                || !submittedCode.trim().equalsIgnoreCase(confirmation.getDeliveryCode())) {
            // Persist the increment in a separate transaction; this transaction
            // is about to be rolled back by the exception below.
            self.incrementFailedAttempts(txId);
            auditService.recordVerificationFailure(actor,
                    "delivery confirmation code check",
                    "transaction:" + txId, clientIp);
            throw new EntityValidationException("Invalid delivery code");
        }

        confirmation.setConfirmed(true);
        confirmation.setConfirmedAt(Instant.now());
        confirmation.setFailedAttempts(0);   // clear the wrong-guess counter on success
        DeliveryConfirmation saved = deliveryConfirmationRepository.save(confirmation);
        log.info("Delivery code confirmed: txId={}", txId);
        return saved;
    }

    /**
     * Marks the ManualDelivery row as DELIVERED — called after a
     * successful code verification.
     */
    @Transactional
    public void markDeliveryCompleted(Long txId) {
        ManualDelivery delivery = manualDeliveryRepository.findByTransactionId(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "No manual delivery record for transaction " + txId));
        delivery.setStatus(LogisticsStatus.DELIVERED);
        delivery.setDeliveredAt(Instant.now());
        manualDeliveryRepository.save(delivery);
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }
}