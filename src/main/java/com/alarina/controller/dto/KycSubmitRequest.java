package com.alarina.controller.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record KycSubmitRequest(

        @NotBlank
        @Pattern(regexp = "^[0-9]{11}$", message = "BVN must be exactly 11 digits")
        String bvn,

        @NotBlank
        @Pattern(regexp = "^[0-9]{11}$", message = "NIN must be exactly 11 digits")
        String nin
) {}