package com.alarina.controller;

import com.alarina.controller.dto.FeeBreakdown;
import com.alarina.controller.dto.TransactionView;
import com.alarina.model.entity.Transaction;
import com.alarina.security.UserPrincipal;
import com.alarina.service.EscrowEngineService;
import com.alarina.service.TransactionFeeService;
import com.alarina.service.UserPrivacyService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.alarina.controller.dto.ConfirmReceiptRequest;
import com.alarina.controller.dto.DeliveryCodeView;
import com.alarina.controller.dto.DispatchRequest;
import com.alarina.model.entity.DeliveryConfirmation;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.enums.DeliveryMode;
import com.alarina.service.ManualDeliveryService;
import com.alarina.service.TransactionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;

/**
 * Endpoints for the escrow lifecycle: fund, dispatch, confirm receipt.
 * All three live under /api/transactions/{id}/* alongside the offer
 * lifecycle endpoints in TransactionController.
 */
@RestController
@RequestMapping("/api/transactions")
public class EscrowController {

    private final EscrowEngineService escrowEngineService;
    private final TransactionService transactionService;
    private final ManualDeliveryService manualDeliveryService;
    private final TransactionFeeService feeService;
    private final UserPrivacyService userPrivacyService;

    public EscrowController(EscrowEngineService escrowEngineService,
                            TransactionService transactionService,
                            ManualDeliveryService manualDeliveryService,
                            TransactionFeeService feeService,
                            UserPrivacyService userPrivacyService) {
        this.escrowEngineService = escrowEngineService;
        this.transactionService = transactionService;
        this.manualDeliveryService = manualDeliveryService;
        this.feeService = feeService;
        this.userPrivacyService = userPrivacyService;
    }

    /** Buyer-only. Simulates payment in Phase 4 — Paystack webhook in Phase 7. */
    @PostMapping("/{id}/fund")
    public ResponseEntity<TransactionView> fund(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Transaction tx = escrowEngineService.fundEscrow(id, principal.getUser());
        return ResponseEntity.ok(toView(tx));
    }

    /** Seller-only. Accepts an optional DispatchRequest body — required for LOCAL_DISPATCH. */
    @PostMapping("/{id}/dispatch")
    public ResponseEntity<TransactionView> dispatch(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) DispatchRequest request) {
        Transaction tx = escrowEngineService.confirmDispatch(id, principal.getUser(), request, null, null);
        return ResponseEntity.ok(toView(tx));
    }

    /** Buyer-only. For LOCAL_DISPATCH, body must include deliveryCode. */
    @PostMapping("/{id}/confirm-receipt")
    public ResponseEntity<TransactionView> confirmReceipt(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) ConfirmReceiptRequest request) {
        String code = (request != null) ? request.deliveryCode() : null;
        Transaction tx = escrowEngineService.confirmReceipt(id, principal.getUser(), code);
        return ResponseEntity.ok(toView(tx));
    }


    /**
     * Returns the delivery code for a LOCAL_DISPATCH transaction. Visible
     * to the buyer, the seller, and admins (auth check delegated to
     * TransactionService.findById).
     */
    @GetMapping("/{id}/delivery-code")
    public ResponseEntity<DeliveryCodeView> getDeliveryCode(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Transaction tx = transactionService.findById(id, principal.getUser());
        if (tx.getDeliveryMode() != DeliveryMode.LOCAL_DISPATCH) {
            throw new EntityValidationException(
                    "Delivery codes only exist for LOCAL_DISPATCH transactions");
        }
        DeliveryConfirmation confirmation = manualDeliveryService.getConfirmation(id);
        return ResponseEntity.ok(new DeliveryCodeView(
                tx.getId(),
                confirmation.getDeliveryCode(),
                confirmation.isConfirmed(),
                confirmation.getFailedAttempts()
        ));
    }

    // ── DTO mapping (duplicated from TransactionController for now) ─────

    private TransactionView toView(Transaction tx) {
        FeeBreakdown fees = feeService.computeBreakdown(tx.getAgreedAmount());
        return new TransactionView(
                tx.getId(),
                tx.getBuyer().getId(),
                userPrivacyService.redactFullName(tx.getBuyer().getFullName()),
                tx.getSeller().getId(),
                userPrivacyService.redactFullName(tx.getSeller().getFullName()),
                tx.getItemTitle(),
                tx.getItemDescription(),
                tx.getAgreedAmount(),
                tx.getStatus().name(),
                tx.getDeliveryMode().name(),
                fees.buyerFee(),
                fees.sellerFee(),
                fees.totalFee(),
                tx.getAcceptedAt(),
                tx.getPaidAt(),
                tx.getDispatchedAt(),
                tx.getDeliveredAt(),
                tx.getCompletedAt(),
                tx.getCreatedAt(),
                tx.getUpdatedAt()
        );
    }
}