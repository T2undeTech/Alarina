package com.alarina.controller.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The identifier a buyer typed into the seller search. */
public record SellerSearchRequest(
        @NotBlank(message = "Enter the seller's email or phone number")
        @Size(max = 100, message = "Identifier must be at most 100 characters")
        String identifier
) {}