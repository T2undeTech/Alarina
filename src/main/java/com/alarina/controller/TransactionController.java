package com.alarina.controller;

import com.alarina.controller.dto.CreateTransactionRequest;
import com.alarina.controller.dto.FeeBreakdown;
import com.alarina.controller.dto.RejectTransactionRequest;
import com.alarina.controller.dto.TransactionView;
import com.alarina.model.entity.Transaction;
import com.alarina.security.UserPrincipal;
import com.alarina.service.FeeAgreementService;
import com.alarina.service.TransactionFeeService;
import com.alarina.service.TransactionService;
import com.alarina.service.UserPrivacyService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.alarina.service.FeeAgreementService;
import java.math.BigDecimal;
import org.springframework.web.bind.annotation.RequestParam;

@RestController
@RequestMapping("/api/transactions")
public class TransactionController {

    private final TransactionService transactionService;
    private final FeeAgreementService feeAgreementService;
    private final TransactionFeeService feeService;
    private final UserPrivacyService userPrivacyService;

    public TransactionController(TransactionService transactionService,
                                 FeeAgreementService feeAgreementService,
                                 TransactionFeeService feeService,
                                 UserPrivacyService userPrivacyService) {
        this.transactionService = transactionService;
        this.feeAgreementService = feeAgreementService;
        this.feeService = feeService;
        this.userPrivacyService = userPrivacyService;
    }

    @PostMapping
    public ResponseEntity<TransactionView> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody CreateTransactionRequest request) {
        Transaction tx = transactionService.createTransaction(
                principal.getUser(), request);
        return ResponseEntity.status(HttpStatus.CREATED).body(toView(tx));
    }

    @GetMapping("/{id}")
    public ResponseEntity<TransactionView> getById(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Transaction tx = transactionService.findById(id, principal.getUser());
        return ResponseEntity.ok(toView(tx));
    }

    @GetMapping("/mine")
    public ResponseEntity<List<TransactionView>> getMine(
            @AuthenticationPrincipal UserPrincipal principal) {
        List<TransactionView> body = transactionService.findForUser(principal.getUser())
                .stream()
                .map(this::toView)
                .toList();
        return ResponseEntity.ok(body);
    }

    @PostMapping("/{id}/cancel")
    public ResponseEntity<TransactionView> cancel(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Transaction tx = transactionService.cancelTransaction(id, principal.getUser(), null);
        return ResponseEntity.ok(toView(tx));
    }

    @PostMapping("/{id}/accept")
    public ResponseEntity<TransactionView> accept(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Transaction tx = transactionService.acceptTransaction(id, principal.getUser());
        return ResponseEntity.ok(toView(tx));
    }

    @PostMapping("/{id}/reject")
    public ResponseEntity<TransactionView> reject(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) RejectTransactionRequest request) {
        String reason = (request != null) ? request.reason() : null;
        Transaction tx = transactionService.rejectTransaction(
                id, principal.getUser(), reason);
        return ResponseEntity.ok(toView(tx));
    }



    /**
     * Live fee calculator. Returns the buyer/seller fee split for a
     * given agreed amount without persisting anything. Powers the
     * pre-transaction fee disclosure UI.
     *
     * <p>Example: GET /api/transactions/calculate-fee?amount=100000
     * → {"agreedAmount":100000, "buyerFee":1000.00, "sellerFee":1000.00,
     *    "buyerPays":101000.00, "sellerNet":99000.00, "totalFee":2000.00}
     */
    @GetMapping("/calculate-fee")
    public ResponseEntity<FeeAgreementService.FeePreview> calculateFee(
            @RequestParam BigDecimal amount) {
        return ResponseEntity.ok(feeAgreementService.calculateFeePreview(amount));
    }

    // ── DTO mapping ─────────────────────────────────────────────────────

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