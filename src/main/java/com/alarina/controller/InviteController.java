package com.alarina.controller;

import com.alarina.controller.dto.GenerateInviteLinkRequest;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.InviteLink;
import com.alarina.model.entity.User;
import com.alarina.repository.UserRepository;
import com.alarina.security.UserPrincipal;
import com.alarina.service.InviteService;
import jakarta.validation.Valid;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.alarina.controller.dto.RejectInviteRequest;
import com.alarina.controller.dto.SendInviteRequest;
import com.alarina.controller.dto.TransactionInviteResponse;
import com.alarina.model.entity.TransactionInvite;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * REST endpoints for the invitation system. Part A covers external
 * invite link generation. Part B will add in-platform send/inbox/
 * accept/reject endpoints.
 */
@RestController
@RequestMapping("/api/invites")
public class InviteController {

    private final InviteService inviteService;
    private final UserRepository userRepository;
    private final String baseUrl;

    public InviteController(InviteService inviteService,
                            UserRepository userRepository,
                            @Value("${alarina.base-url:http://localhost:8080}") String baseUrl) {
        this.inviteService = inviteService;
        this.userRepository = userRepository;
        this.baseUrl = baseUrl;
    }

    /**
     * Generate a fresh single-use invite link for the authenticated user.
     * Accepts an optional note in the request body.
     *
     * <p>{@code shareUrl} is the human-shareable URL pointing to the
     * registration endpoint with the token as a query param.
     */
    @PostMapping("/generate-link")
    public ResponseEntity<InviteLinkResponse> generateLink(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody(required = false) GenerateInviteLinkRequest request) {
        User inviter = userRepository.findById(principal.getUserId())
                .orElseThrow(() -> new EntityValidationException(
                        "Authenticated user not found: " + principal.getUserId()));

        String note = (request != null) ? request.note() : null;
        InviteLink link = inviteService.generateInviteLink(inviter, note);

        String shareUrl = baseUrl + "/api/auth/register?token=" + link.getToken();
        return ResponseEntity.ok(new InviteLinkResponse(
                link.getId(),
                link.getToken(),
                shareUrl,
                link.getNote(),
                link.isUsed(),
                link.getExpiresAt(),
                link.getCreatedAt()));
    }


    // ══════════════════════════════════════════════════════════════════
    // Part B — In-platform transaction invites
    // ══════════════════════════════════════════════════════════════════

    /**
     * Send an in-platform invite to another registered user (by email or phone).
     */
    @PostMapping("/send")
    public ResponseEntity<TransactionInviteResponse> sendInvite(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody SendInviteRequest request) {
        User sender = userRepository.findById(principal.getUserId())
                .orElseThrow(() -> new EntityValidationException(
                        "Authenticated user not found: " + principal.getUserId()));
        TransactionInvite invite = inviteService.sendInPlatformInvite(sender, request);
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(invite));
    }

    /**
     * Authenticated user's inbox — their PENDING invites.
     */
    @GetMapping("/inbox")
    public ResponseEntity<List<TransactionInviteResponse>> inbox(
            @AuthenticationPrincipal UserPrincipal principal) {
        User recipient = userRepository.findById(principal.getUserId())
                .orElseThrow(() -> new EntityValidationException(
                        "Authenticated user not found: " + principal.getUserId()));
        List<TransactionInviteResponse> invites = inviteService.listInbox(recipient)
                .stream().map(this::toResponse).toList();
        return ResponseEntity.ok(invites);
    }

    @PostMapping("/{id}/accept")
    public ResponseEntity<TransactionInviteResponse> acceptInvite(
            @PathVariable("id") Long inviteId,
            @AuthenticationPrincipal UserPrincipal principal) {
        User accepter = userRepository.findById(principal.getUserId())
                .orElseThrow(() -> new EntityValidationException(
                        "Authenticated user not found: " + principal.getUserId()));
        TransactionInvite invite = inviteService.acceptInvite(inviteId, accepter);
        return ResponseEntity.ok(toResponse(invite));
    }

    @PostMapping("/{id}/reject")
    public ResponseEntity<TransactionInviteResponse> rejectInvite(
            @PathVariable("id") Long inviteId,
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody(required = false) RejectInviteRequest request) {
        User rejecter = userRepository.findById(principal.getUserId())
                .orElseThrow(() -> new EntityValidationException(
                        "Authenticated user not found: " + principal.getUserId()));
        String reason = (request != null) ? request.reason() : null;
        TransactionInvite invite = inviteService.rejectInvite(inviteId, rejecter, reason);
        return ResponseEntity.ok(toResponse(invite));
    }

    private TransactionInviteResponse toResponse(TransactionInvite i) {
        return new TransactionInviteResponse(
                i.getId(),
                i.getSender().getId(), i.getSender().getFullName(),
                i.getRecipient().getId(), i.getRecipient().getFullName(),
                i.getRecipientIdentifier(),
                i.getItemTitle(), i.getProposedAmount(),
                i.getIntent(), i.getMessage(),
                i.getStatus(),
                i.getExpiresAt(), i.getAcceptedAt(), i.getRejectedAt(),
                i.getRejectionReason(),
                i.getCreatedAt());
    }

    /**
     * Response payload for the generate-link endpoint.
     */
    public record InviteLinkResponse(
            Long linkId,
            String token,
            String shareUrl,
            String note,
            boolean used,
            Instant expiresAt,
            Instant createdAt
    ) {}
}