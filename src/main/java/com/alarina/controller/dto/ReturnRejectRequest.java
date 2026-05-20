package com.alarina.controller.dto;

import jakarta.validation.constraints.Size;

public record ReturnRejectRequest(
        @Size(max = 500) String reason
) {}