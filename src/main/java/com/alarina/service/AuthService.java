package com.alarina.service;

import com.alarina.controller.dto.AuthResponse;
import com.alarina.controller.dto.LoginRequest;
import com.alarina.model.entity.User;
import com.alarina.security.UserPrincipal;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

@Service
public class AuthService {

    private final AuthenticationManager authenticationManager;
    private final JwtService jwtService;

    public AuthService(AuthenticationManager authenticationManager, JwtService jwtService) {
        this.authenticationManager = authenticationManager;
        this.jwtService = jwtService;
    }

    public AuthResponse login(LoginRequest request) {
        String email = request.email().trim().toLowerCase();

        // Delegates to Spring Security's AuthenticationManager, which:
        //   1. Calls CustomUserDetailsService.loadUserByUsername(email)
        //   2. Uses PasswordEncoder to verify the submitted password against the stored hash
        //   3. Checks UserDetails flags (enabled, accountNonLocked, etc.)
        //   4. On success: returns Authentication with principal = UserPrincipal
        //   5. On failure: throws BadCredentialsException / DisabledException / etc.
        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(email, request.password())
        );

        UserPrincipal principal = (UserPrincipal) authentication.getPrincipal();
        User user = principal.getUser();

        String accessToken = jwtService.generateToken(principal);
        String refreshToken = jwtService.generateRefreshToken(principal);

        return new AuthResponse(
                accessToken,
                refreshToken,
                "Bearer",
                user.getId(),
                user.getEmail(),
                user.getRole().name()
        );
    }
}