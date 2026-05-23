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