package com.alarina.controller;

import com.alarina.controller.dto.DisputeCreate;
import com.alarina.controller.dto.DisputeResolveRequest;
import com.alarina.controller.dto.DisputeView;
import com.alarina.model.entity.Dispute;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.security.UserPrincipal;
import com.alarina.service.DisputeService;
import com.alarina.service.UserPrivacyService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/disputes")
public class DisputeController {

    private final DisputeService disputeService;
    private final UserPrivacyService userPrivacyService;

    public DisputeController(DisputeService disputeService,
                             UserPrivacyService userPrivacyService) {
        this.disputeService = disputeService;
        this.userPrivacyService = userPrivacyService;
    }

    /** Buyer or seller. Raises a dispute against a transaction. */
    @PostMapping
    public ResponseEntity<DisputeView> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody DisputeCreate request) {
        // null reasonType: this generic REST path carries no structured reason
        // category (obs 9) — that signal comes from the buyer's browser form.
        // null is the pre-obs-9 fall-through (no delivered-signal), consistent
        // with the seller-raise path.
        Dispute d = disputeService.createDispute(
                request.transactionId(), principal.getUser(), request.reason(), null);
        return ResponseEntity.status(HttpStatus.CREATED).body(toView(d));
    }

    /** Admin only. Moves an OPEN dispute to UNDER_REVIEW. */
    @PostMapping("/{id}/start-review")
    public ResponseEntity<DisputeView> startReview(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Dispute d = disputeService.startReview(id, principal.getUser());
        return ResponseEntity.ok(toView(d));
    }

    /** Admin only. Resolves a dispute and applies the financial outcome. */
    @PostMapping("/{id}/resolve")
    public ResponseEntity<DisputeView> resolve(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody DisputeResolveRequest request) {
        Dispute d = disputeService.resolve(id, principal.getUser(),
                request.outcome(), request.notes(), request.notes(),
                request.partialRefundAmount(),
                request.faultType(), false);
        return ResponseEntity.ok(toView(d));
    }

    /** Admin only. Closes a RESOLVED dispute. */
    @PostMapping("/{id}/close")
    public ResponseEntity<DisputeView> close(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Dispute d = disputeService.close(id, principal.getUser());
        return ResponseEntity.ok(toView(d));
    }

    /** Either party (or admin). Fetches a single dispute. */
    @GetMapping("/{id}")
    public ResponseEntity<DisputeView> getOne(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        Dispute d = disputeService.fetchForViewer(id, principal.getUser());
        return ResponseEntity.ok(toView(d));
    }

    private DisputeView toView(Dispute d) {
        Transaction tx = d.getTransaction();
        User raisedBy = d.getRaisedBy();
        User resolvedBy = d.getResolvedBy();  // nullable
        return new DisputeView(
                d.getId(),
                tx.getId(),
                tx.getItemTitle(),
                raisedBy.getId(),
                userPrivacyService.redactFullName(raisedBy.getFullName()),
                resolvedBy != null ? resolvedBy.getId() : null,
                resolvedBy != null
                        ? userPrivacyService.redactFullName(resolvedBy.getFullName())
                        : null,
                d.getReason(),
                d.getResolutionNotes(),
                d.getStatus().name(),
                d.getOutcome().name(),
                d.getResolvedAt(),
                d.getCreatedAt(),
                d.getUpdatedAt()
        );
    }
}