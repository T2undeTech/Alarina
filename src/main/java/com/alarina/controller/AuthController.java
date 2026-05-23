package com.alarina.controller;

import com.alarina.controller.dto.AuthResponse;
import com.alarina.controller.dto.LoginRequest;
import com.alarina.controller.dto.RegisterRequest;
import com.alarina.controller.dto.RegisterResponse;
import com.alarina.model.entity.User;
import com.alarina.service.AuthService;
import com.alarina.service.UserService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.alarina.service.InviteService;
import org.springframework.web.bind.annotation.RequestParam;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final UserService userService;
    private final AuthService authService;
    private final InviteService inviteService;

    public AuthController(UserService userService, AuthService authService, InviteService inviteService) {
        this.userService = userService;
        this.authService = authService;
        this.inviteService = inviteService;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(@Valid @RequestBody RegisterRequest request, @RequestParam(value = "token", required = false) String inviteToken) {
        User user = userService.register(request);

        // Process invite token if provided. NEVER throws — invite failures
        // are logged inside the service and do not propagate.
        inviteService.processExternalInviteOnSignup(inviteToken, user);

        RegisterResponse body = new RegisterResponse(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                user.getRole().name(),
                user.getKycStatus().name()
        );

        return ResponseEntity.status(HttpStatus.CREATED).body(body);
    }

    @PostMapping("/login")
    public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest request) {
        AuthResponse body = authService.login(request);
        return ResponseEntity.ok(body);
    }
}