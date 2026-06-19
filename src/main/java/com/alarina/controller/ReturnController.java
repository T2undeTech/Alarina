package com.alarina.controller;

import com.alarina.controller.dto.ReturnAcceptRequest;
import com.alarina.controller.dto.ReturnProposeCostRequest;
import com.alarina.controller.dto.ReturnRejectRequest;
import com.alarina.controller.dto.ReturnRequestCreate;
import com.alarina.controller.dto.ReturnRequestView;
import com.alarina.controller.dto.ReturnShipRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.enums.ReturnShippingMethod;
import com.alarina.model.entity.ReturnRequest;
import com.alarina.model.entity.Transaction;
import com.alarina.model.entity.User;
import com.alarina.model.enums.ReturnShippingMethod;
import com.alarina.security.UserPrincipal;
import com.alarina.service.ReturnService;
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

/**
 * Endpoints for the buyer-initiated return flow. Authorization is
 * enforced inside ReturnService against the underlying transaction's
 * buyer and seller fields.
 */
@RestController
@RequestMapping("/api/returns")
public class ReturnController {

    private final ReturnService returnService;
    private final UserPrivacyService userPrivacyService;

    public ReturnController(ReturnService returnService,
                            UserPrivacyService userPrivacyService) {
        this.returnService = returnService;
        this.userPrivacyService = userPrivacyService;
    }

    /** Buyer-only. Creates a return request on a COMPLETED transaction. */
    @PostMapping
    public ResponseEntity<ReturnRequestView> create(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody ReturnRequestCreate request) {
        ReturnRequest rr = returnService.raiseReturnRequest(
                request.transactionId(), principal.getUser(), request.reason());
        return ResponseEntity.status(HttpStatus.CREATED).body(toView(rr));
    }

    /** Either party. Proposes a return-logistics cost during the REQUESTED phase. */
    @PostMapping("/{id}/propose-cost")
    public ResponseEntity<ReturnRequestView> proposeCost(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody ReturnProposeCostRequest request) {
        ReturnRequest rr = returnService.proposeCost(id, principal.getUser(),
                request.cost(), request.message());
        return ResponseEntity.ok(toView(rr));
    }

    /** Seller-only. Accepts the return: return address, contact phone, and
     *  preferred shipping method (the enum name, mapped via valueOf). */
    @PostMapping("/{id}/accept")
    public ResponseEntity<ReturnRequestView> accept(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody ReturnAcceptRequest request) {
        ReturnShippingMethod method;
        try {
            method = ReturnShippingMethod.valueOf(request.shippingMethod().trim());
        } catch (IllegalArgumentException e) {
            throw new EntityValidationException(
                    "Invalid shipping method: " + request.shippingMethod());
        }
        ReturnRequest rr = returnService.acceptReturn(id, principal.getUser(),
                request.returnAddress(), request.contactPhone(), method);
        return ResponseEntity.ok(toView(rr));
    }

    /** Seller-only. Rejects the return with an optional reason. */
    @PostMapping("/{id}/reject")
    public ResponseEntity<ReturnRequestView> reject(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody(required = false) ReturnRejectRequest request) {
        String reason = (request != null) ? request.reason() : null;
        ReturnRequest rr = returnService.rejectReturn(id, principal.getUser(), reason);
        return ResponseEntity.ok(toView(rr));
    }

    /** Buyer-only. Marks the item as shipped back, recording the carrier the buyer engaged. */
    @PostMapping("/{id}/ship")
    public ResponseEntity<ReturnRequestView> ship(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id,
            @Valid @RequestBody ReturnShipRequest request) {
        ReturnRequest rr = returnService.markShipped(id, principal.getUser(),
                request.carrierName(), request.carrierPhone(), request.cost(), null);
        return ResponseEntity.ok(toView(rr));
    }

    /** Seller-only. Confirms receipt; triggers the refund-intent flip. For a
     *  LOCAL_DISPATCH return the service requires the collection code, which this
     *  legacy REST endpoint doesn't supply — such returns must be confirmed via
     *  the seller console. Standard Courier returns confirm fine here. */
    @PostMapping("/{id}/confirm-receipt")
    public ResponseEntity<ReturnRequestView> confirmReceipt(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        ReturnRequest rr = returnService.confirmReceived(id, principal.getUser(), null);
        return ResponseEntity.ok(toView(rr));
    }

    /** Either party. Escalates a live return (REQUESTED/ACCEPTED/IN_TRANSIT) for
     *  admin review; grounds are derived server-side from role + return state.
     *  This REST path supplies no free-text detail (null). */
    @PostMapping("/{id}/escalate")
    public ResponseEntity<ReturnRequestView> escalate(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        ReturnRequest rr = returnService.escalateReturn(id, principal.getUser(), null);
        return ResponseEntity.ok(toView(rr));
    }

    /** Either party (or admin). Fetches a single return request. */
    @GetMapping("/{id}")
    public ResponseEntity<ReturnRequestView> getOne(
            @AuthenticationPrincipal UserPrincipal principal,
            @PathVariable Long id) {
        // Use the same service method as the mutating endpoints (it loads
        // and authorizes); we cheat slightly by calling it via a fresh
        // read-only path. For now, just fetch directly — admin auth is
        // handled by GlobalExceptionHandler routing the AccessDeniedException
        // upstream if the user isn't allowed.
        ReturnRequest rr = returnService.fetchForViewer(id, principal.getUser());
        return ResponseEntity.ok(toView(rr));
    }

    private ReturnRequestView toView(ReturnRequest rr) {
        Transaction tx = rr.getTransaction();
        User buyer = tx.getBuyer();
        User seller = tx.getSeller();
        return new ReturnRequestView(
                rr.getId(),
                tx.getId(),
                buyer.getId(),
                userPrivacyService.redactFullName(buyer.getFullName()),
                seller.getId(),
                userPrivacyService.redactFullName(seller.getFullName()),
                rr.getReason(),
                rr.getStatus().name(),
                rr.getNegotiationRounds(),
                rr.getRespondedAt(),
                rr.getCompletedAt(),
                rr.getCreatedAt(),
                rr.getUpdatedAt()
        );
    }
}