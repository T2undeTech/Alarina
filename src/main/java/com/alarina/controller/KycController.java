package com.alarina.controller;

import com.alarina.controller.dto.KycReviewRequest;
import com.alarina.controller.dto.KycStatusResponse;
import com.alarina.controller.dto.KycSubmissionResponse;
import com.alarina.controller.dto.KycSubmitRequest;
import com.alarina.model.entity.User;
import com.alarina.security.UserPrincipal;
import com.alarina.service.KycService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/kyc")
public class KycController {

    private final KycService kycService;

    public KycController(KycService kycService) {
        this.kycService = kycService;
    }

    @PostMapping("/submit")
    public ResponseEntity<KycStatusResponse> submit(
            @AuthenticationPrincipal UserPrincipal principal,
            @Valid @RequestBody KycSubmitRequest request) {

        User updated = kycService.submit(principal.getUser(), request);
        return ResponseEntity.ok(toStatusResponse(updated));
    }

    @GetMapping("/status")
    public ResponseEntity<KycStatusResponse> getStatus(
            @AuthenticationPrincipal UserPrincipal principal) {
        return ResponseEntity.ok(toStatusResponse(principal.getUser()));
    }

    @GetMapping("/pending")
    public ResponseEntity<List<KycSubmissionResponse>> getPending() {
        List<KycSubmissionResponse> body = kycService.getPending().stream()
                .map(this::toSubmissionResponse)
                .toList();
        return ResponseEntity.ok(body);
    }

    @PostMapping("/{userId}/approve")
    public ResponseEntity<KycSubmissionResponse> approve(@PathVariable Long userId) {
        User approved = kycService.approve(userId);
        return ResponseEntity.ok(toSubmissionResponse(approved));
    }

    @PostMapping("/{userId}/reject")
    public ResponseEntity<KycSubmissionResponse> reject(
            @PathVariable Long userId,
            @Valid @RequestBody(required = false) KycReviewRequest request) {

        String reason = (request != null) ? request.reason() : null;
        User rejected = kycService.reject(userId, reason);
        return ResponseEntity.ok(toSubmissionResponse(rejected));
    }

    // ── DTO mapping helpers ──────────────────────────────────────────────

    private KycStatusResponse toStatusResponse(User user) {
        return new KycStatusResponse(
                user.getId(),
                user.getEmail(),
                user.getKycStatus().name(),
                user.getKycVerifiedAt()
        );
    }

    private KycSubmissionResponse toSubmissionResponse(User user) {
        return new KycSubmissionResponse(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                user.getPhoneNumber(),
                user.getBvn(),
                user.getNin(),
                user.getKycStatus().name(),
                user.getKycVerifiedAt()
        );
    }
}