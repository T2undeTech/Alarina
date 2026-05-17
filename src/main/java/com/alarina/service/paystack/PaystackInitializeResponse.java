package com.alarina.service.paystack;

public record PaystackInitializeResponse(
        String authorizationUrl,
        String accessCode,
        String reference
) {}