package com.example.aiticketassistant.interfaces.rest;

import com.example.aiticketassistant.application.query.SearchKnowledgeQuery;
import com.example.aiticketassistant.application.query.SearchKnowledgeQueryHandler;
import com.example.aiticketassistant.application.support.BlockingExecutor;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@Validated
@RestController
@RequestMapping("/knowledge")
public class KnowledgeController {
    private final SearchKnowledgeQueryHandler handler;
    private final BlockingExecutor blockingExecutor;

    public KnowledgeController(SearchKnowledgeQueryHandler handler, BlockingExecutor blockingExecutor) {
        this.handler = handler;
        this.blockingExecutor = blockingExecutor;
    }

    @GetMapping("/search")
    public Mono<List<Map<String, Object>>> search(
            @RequestParam @NotBlank(message = "query must not be blank") String query,
            @RequestParam(defaultValue = "5")
            @Min(value = 1, message = "limit must be between 1 and 20")
            @Max(value = 20, message = "limit must be between 1 and 20") int limit) {
        return blockingExecutor.execute(() -> handler.handle(new SearchKnowledgeQuery(query, limit)).stream()
                .map(result -> Map.<String, Object>of(
                        "id", result.chunk().id(),
                        "title", result.chunk().title(),
                        "source", result.chunk().source(),
                        "content", result.chunk().content(),
                        "score", result.finalScore()))
                .toList());
    }
}
