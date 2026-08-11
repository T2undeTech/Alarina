package com.alarina.service;

import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.DeliveryConfirmation;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.repository.DeliveryConfirmationRepository;
import com.alarina.repository.ReturnRequestRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Admin-domain actions on locked delivery/return codes, kept separate from the
 * transaction flows they touch (the ModerationService precedent). A code locks
 * after EscrowConstants.MAX_WRONG_CODE_ATTEMPTS wrong guesses; an admin resets
 * it here so a legitimate locked-out party can retry.
 *
 * Each reset makes TWO state writes atomically in one transaction — the counter
 * back to zero and the unlock-request flag back to false (without the flag-clear
 * the user's button would never revert). The SECURITY_EVENT audit row is
 * best-effort (the house audit pattern swallows its own failures), so it is NOT
 * part of the atomic guarantee: the two-writes-together rule covers this table;
 * the both-or-neither moderation_events doctrine does not apply here.
 */
@Service
public class LockedCodeAdminService {

    private final DeliveryConfirmationRepository deliveryConfirmationRepository;
    private final ReturnRequestRepository returnRequestRepository;
    private final AuditService auditService;

    public LockedCodeAdminService(DeliveryConfirmationRepository deliveryConfirmationRepository,
                                  ReturnRequestRepository returnRequestRepository,
                                  AuditService auditService) {
        this.deliveryConfirmationRepository = deliveryConfirmationRepository;
        this.returnRequestRepository = returnRequestRepository;
        this.auditService = auditService;
    }

    /**
     * Reset a locked FORWARD delivery code (buyer's confirm-receipt for
     * LOCAL_DISPATCH, or seller's confirm-collection for PICKUP - both use the
     * same DeliveryConfirmation counter). Resolves and returns the party who
     * enters the code (buyer for LOCAL_DISPATCH, seller for PICKUP) so the
     * controller can notify them post-commit WITHOUT touching a lazy proxy -
     * the buyer/seller are dereferenced here, inside the open session.
     */
    @Transactional
    public User resetForwardLock(Long txId, User admin) {
        DeliveryConfirmation dc = deliveryConfirmationRepository.findByTransactionId(txId)
                .orElseThrow(() -> new EntityValidationException(
                        "No delivery confirmation found for transaction " + txId));
        int priorCount = dc.getFailedAttempts();
        dc.setFailedAttempts(0);
        dc.setUnlockRequested(false);
        deliveryConfirmationRepository.save(dc);
        auditService.recordSecurityEvent(admin, "transaction:" + txId,
                "Admin reset forward delivery-code lock on transaction " + txId
                        + " - was " + priorCount + " failed attempts");
        Transaction tx = dc.getTransaction();
        // Resolve the enterer while the session is open (avoids a lazy proxy in
        // the controller's post-commit notification).
        return tx.getDeliveryMode().name().equals("PICKUP")
                ? tx.getSeller() : tx.getBuyer();
    }

    /**
     * Reset a locked RETURN collection code (seller's confirm-receipt on a
     * return). Resolves and returns the seller (the enterer) so the controller
     * can notify them post-commit without touching a lazy proxy - dereferenced
     * here inside the open session.
     */
    @Transactional
    public User resetReturnLock(Long returnId, User admin) {
        ReturnRequest rr = returnRequestRepository.findById(returnId)
                .orElseThrow(() -> new EntityValidationException(
                        "Return not found: " + returnId));
        int priorCount = rr.getReturnCodeFailedAttempts() == null
                ? 0 : rr.getReturnCodeFailedAttempts();
        rr.setReturnCodeFailedAttempts(0);
        rr.setReturnUnlockRequested(false);
        returnRequestRepository.save(rr);
        auditService.recordSecurityEvent(admin, "return:" + returnId,
                "Admin reset return delivery-code lock on return " + returnId
                        + " - was " + priorCount + " failed attempts");
        return rr.getTransaction().getSeller();
    }
}