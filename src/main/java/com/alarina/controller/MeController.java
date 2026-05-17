package com.alarina.controller;

import com.alarina.controller.dto.MeResponse;
import com.alarina.model.entity.User;
import com.alarina.security.UserPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/me")
public class MeController {

    @GetMapping
    public MeResponse me(@AuthenticationPrincipal UserPrincipal principal) {
        User user = principal.getUser();
        return new MeResponse(
                user.getId(),
                user.getEmail(),
                user.getFullName(),
                user.getPhoneNumber(),
                user.getRole().name(),
                user.getKycStatus().name(),
                user.isEnabled()
        );
    }
}