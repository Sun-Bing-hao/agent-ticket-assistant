package com.example.aiticketassistant.application.memory;

import java.util.List;

public interface ConversationMemoryPort {
    List<ConversationTurn> recentMessages(String sessionId, int maxMessages);

    void appendExchange(String sessionId, ConversationTurn userTurn, ConversationTurn assistantTurn);

    void clear(String sessionId);
}
