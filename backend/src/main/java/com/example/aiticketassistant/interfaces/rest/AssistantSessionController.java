package com.example.aiticketassistant.interfaces.rest;

import com.example.aiticketassistant.application.memory.ConversationMemoryPort;
import com.example.aiticketassistant.application.memory.ConversationTurn;
import com.example.aiticketassistant.application.support.BlockingExecutor;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@Validated
@RestController
@RequestMapping("/assistant/sessions")
public class AssistantSessionController {
    private final ConversationMemoryPort conversationMemory;
    private final BlockingExecutor blockingExecutor;
    private final int maxMessages;

    public AssistantSessionController(
            ConversationMemoryPort conversationMemory,
            BlockingExecutor blockingExecutor,
            AssistantProperties properties) {
        this.conversationMemory = conversationMemory;
        this.blockingExecutor = blockingExecutor;
        this.maxMessages = Math.max(2, (properties == null ? 5 : properties.redis().sessionMaxTurns()) * 2);
    }

    @GetMapping("/{sessionId}/history")
    public Mono<Map<String, Object>> history(
            @PathVariable @NotBlank(message = "sessionId must not be blank") String sessionId) {
        return blockingExecutor.execute(() -> {
            List<ConversationTurn> messages = conversationMemory.recentMessages(sessionId, maxMessages);
            return Map.of(
                    "sessionId", sessionId,
                    "turnCount", messages.size() / 2,
                    "messages", messages);
        });
    }

    @DeleteMapping("/{sessionId}")
    public Mono<Map<String, Object>> clear(
            @PathVariable @NotBlank(message = "sessionId must not be blank") String sessionId) {
        return blockingExecutor.execute(() -> {
            conversationMemory.clear(sessionId);
            return Map.of("sessionId", sessionId, "cleared", true);
        });
    }
}
