package com.example.aiticketassistant.application.memory;

import java.time.Instant;

public record ConversationTurn(
        String role,
        String content,
        String intent,
        String referencedProductId,
        String referencedOrderNo,
        Instant timestamp) {
    public static ConversationTurn user(String content, String referencedProductId, String referencedOrderNo) {
        return new ConversationTurn("user", content, null, referencedProductId, referencedOrderNo, Instant.now());
    }

    public static ConversationTurn assistant(String content, String intent, String referencedProductId, String referencedOrderNo) {
        return new ConversationTurn("assistant", content, intent, referencedProductId, referencedOrderNo, Instant.now());
    }
}
