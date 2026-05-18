package com.alarina.controller.dto;

public record DeliveryCodeView(
        Long transactionId,
        String deliveryCode,
        boolean confirmed,
        int failedAttempts
) {}