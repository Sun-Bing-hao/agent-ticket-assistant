package com.example.aiticketassistant.interfaces.sse;

import com.example.aiticketassistant.application.assistant.AssistantRequest;
import com.example.aiticketassistant.application.assistant.AssistantWorkflowService;
import com.example.aiticketassistant.application.support.RateLimiterPort;
import com.example.aiticketassistant.domain.shared.RateLimitExceededException;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import com.example.aiticketassistant.interfaces.dto.AssistantSseEvent;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@Validated
@RestController
@RequestMapping("/assistant")
public class AssistantStreamController {
    private static final RateLimiterPort UNLIMITED =
            (scope, subject, maxRequests, window) -> new RateLimiterPort.RateLimitDecision(true, maxRequests, 0L);

    private final AssistantWorkflowService workflowService;
    private final RateLimiterPort rateLimiter;
    private final int maxRequests;
    private final Duration rateWindow;

    public AssistantStreamController(AssistantWorkflowService workflowService) {
        this(workflowService, UNLIMITED, 15, Duration.ofMinutes(1));
    }

    @Autowired
    public AssistantStreamController(
            AssistantWorkflowService workflowService,
            RateLimiterPort rateLimiter,
            AssistantProperties properties) {
        this(
                workflowService,
                rateLimiter,
                properties == null ? 15 : properties.redis().rateLimitMaxRequests(),
                properties == null ? Duration.ofMinutes(1) : properties.redis().rateLimitWindow());
    }

    public AssistantStreamController(
            AssistantWorkflowService workflowService,
            RateLimiterPort rateLimiter,
            int maxRequests,
            Duration rateWindow) {
        this.workflowService = workflowService;
        this.rateLimiter = rateLimiter == null ? UNLIMITED : rateLimiter;
        this.maxRequests = Math.max(1, maxRequests);
        this.rateWindow = rateWindow == null ? Duration.ofMinutes(1) : rateWindow;
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<Flux<ServerSentEvent<AssistantSseEvent>>> stream(
            @RequestParam @NotBlank String message,
            @RequestParam(defaultValue = "CUST-1001") String customerId,
            @RequestParam(required = false) String orderNo,
            @RequestParam(required = false) String sessionId) {
        RateLimiterPort.RateLimitDecision decision =
                rateLimiter.check("assistant-stream", customerId, maxRequests, rateWindow);
        if (!decision.allowed()) {
            throw new RateLimitExceededException(
                    "请求过于频繁，请 " + decision.retryAfterSeconds() + " 秒后再试",
                    decision.retryAfterSeconds());
        }

        AssistantRequest request = new AssistantRequest(
                sessionId == null || sessionId.isBlank() ? "session-" + UUID.randomUUID() : sessionId,
                customerId,
                orderNo,
                message);
        Flux<ServerSentEvent<AssistantSseEvent>> stream = workflowService.stream(request)
                .map(event -> ServerSentEvent.<AssistantSseEvent>builder()
                        .event(event.type().wireName())
                        .data(new AssistantSseEvent(event.type().wireName(), event.message(), event.payload(), event.timestamp()))
                        .build());
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform")
                .header("X-Accel-Buffering", "no")
                .header("X-RateLimit-Remaining", String.valueOf(decision.remaining()))
                .header(HttpHeaders.CONNECTION, "keep-alive")
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(stream);
    }
}
