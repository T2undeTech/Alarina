package com.alarina.controller;

import com.alarina.controller.dto.RedactedUserView;
import com.alarina.exception.EntityValidationException;
import com.alarina.model.entity.User;
import com.alarina.repository.UserRepository;
import com.alarina.service.UserPrivacyService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/users")
public class UserController {

    private final UserRepository userRepository;
    private final UserPrivacyService userPrivacyService;

    public UserController(UserRepository userRepository,
                          UserPrivacyService userPrivacyService) {
        this.userRepository = userRepository;
        this.userPrivacyService = userPrivacyService;
    }

    /**
     * Public profile view of a user with all PII masked. Any authenticated
     * user can call this — typical use case is a buyer or seller viewing
     * their transaction counterparty's profile.
     */
    @GetMapping("/{userId}/public")
    public ResponseEntity<RedactedUserView> getPublicProfile(@PathVariable Long userId) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new EntityValidationException(
                        "User not found: " + userId));
        return ResponseEntity.ok(userPrivacyService.toRedactedView(user));
    }

    /**
     * Admin-only data erasure. Anonymizes the user's PII and disables the
     * account. Authorization is enforced inside the service via
     * @PreAuthorize, so a non-admin call to this endpoint returns 403.
     */
    @PostMapping("/{userId}/erase")
    public ResponseEntity<RedactedUserView> eraseUserData(@PathVariable Long userId) {
        User erased = userPrivacyService.eraseUserData(userId);
        return ResponseEntity.ok(userPrivacyService.toRedactedView(erased));
    }
}