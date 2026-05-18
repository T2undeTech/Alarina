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

/**
 * Endpoints for the escrow lifecycle: fund, dispatch, confirm receipt.
 * All three live under /api/transactions/{id}/* alongside the offer
 * lifecycle endpoints in TransactionController.
 */
@RestController
@RequestMapping("/api/transactions")
public class EscrowController {

    private final EscrowEngineService escrowEngineService;
    private final TransactionFeeService feeService;
    private final UserPrivacyService userPrivacyService;

    public EscrowController(EscrowEngineService escrowEngineService,
                            TransactionFeeService feeService,
                            UserPrivacyService userPrivacyService) {
        this.escrowEngineService = escrowEngineService;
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

    /** Seller-only. Marks the goods as shipped. */
    @PostMapping("/{id}/dispatch")
    public ResponseEntity<TransactionView> dispatch(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Transaction tx = escrowEngineService.confirmDispatch(id, principal.getUser());
        return ResponseEntity.ok(toView(tx));
    }

    /** Buyer-only. Confirms receipt and immediately releases the funds. */
    @PostMapping("/{id}/confirm-receipt")
    public ResponseEntity<TransactionView> confirmReceipt(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Transaction tx = escrowEngineService.confirmReceipt(id, principal.getUser());
        return ResponseEntity.ok(toView(tx));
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