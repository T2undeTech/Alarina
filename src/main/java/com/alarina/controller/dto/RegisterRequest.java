package com.alarina.controller.dto;

import com.alarina.model.enums.UserRole;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterRequest(

        @NotBlank
        @Email
        @Size(max = 255)
        String email,

        @NotBlank
        @Size(min = 8, max = 100, message = "Password must be 8 to 100 characters")
        String password,

        @NotBlank
        @Size(min = 2, max = 150)
        String fullName,

        @NotBlank
        @Pattern(
                regexp = "^\\+?[0-9]{10,20}$",
                message = "Phone must be 10 to 20 digits, optionally prefixed with +"
        )
        String phoneNumber,

        @NotNull
        UserRole role
) {}