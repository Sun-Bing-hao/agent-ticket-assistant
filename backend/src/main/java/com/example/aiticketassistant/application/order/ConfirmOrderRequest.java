package com.example.aiticketassistant.application.order;

import jakarta.validation.constraints.NotBlank;

public record ConfirmOrderRequest(
        @NotBlank(message = "customerId must not be blank") String customerId,
        @NotBlank(message = "sessionId must not be blank") String sessionId) {}
