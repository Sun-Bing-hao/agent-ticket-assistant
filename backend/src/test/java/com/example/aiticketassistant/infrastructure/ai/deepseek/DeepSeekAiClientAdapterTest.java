package com.example.aiticketassistant.infrastructure.ai.deepseek;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.aiticketassistant.application.agent.AiRequest;
import com.example.aiticketassistant.application.agent.AiResponse;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.ExchangeFunction;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

class DeepSeekAiClientAdapterTest {
    @Test
    void fallsBackGracefullyWhenKeyIsPlaceholder() {
        AssistantProperties props = properties("replace-with-your-deepseek-key", "https://api.deepseek.com", 16000L);
        DeepSeekAiClientAdapter adapter = new DeepSeekAiClientAdapter(props, WebClient.builder());

        AiResponse response = adapter.complete(new AiRequest("DirectQwen", "sys", "hello", Map.of(), false));

        assertThat(response.fallback()).isTrue();
        assertThat(response.text()).contains("DEEPSEEK_API_KEY");
    }

    @Test
    void callsDeepSeekChatCompletionsAndNormalizesUrl() {
        AssistantProperties props = properties("sk-test-valid-key", "https://api.deepseek.com/", 16000L);
        ExchangeFunction exchange = request -> {
            assertThat(request.url().toString()).isEqualTo("https://api.deepseek.com/chat/completions");
            assertThat(request.headers().getFirst(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer sk-test-valid-key");
            String body = "{\"choices\":[{\"message\":{\"content\":\"{\\\"intent\\\":\\\"QUERY_ORDER\\\",\\\"tool_calls\\\":[]}\"}}]}";
            return Mono.just(ClientResponse.create(HttpStatus.OK)
                    .header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
                    .body(body)
                    .build());
        };
        DeepSeekAiClientAdapter adapter = new DeepSeekAiClientAdapter(props, WebClient.builder().exchangeFunction(exchange));

        AiResponse response = adapter.complete(new AiRequest("IntentAgent", "Return strict JSON", "查订单", Map.of(), true));

        assertThat(response.fallback()).isFalse();
        assertThat(response.metadata()).containsEntry("provider", "deepseek").containsEntry("model", "deepseek-chat");
        assertThat(response.text()).contains("QUERY_ORDER");
    }

    private static AssistantProperties properties(String key, String baseUrl, long maxTokens) {
        return new AssistantProperties(
                new AssistantProperties.Ai(
                        "deepseek",
                        "",
                        "",
                        key,
                        baseUrl,
                        "deepseek-chat",
                        "claude-opus-4-7",
                        "qwen-plus",
                        maxTokens,
                        Duration.ofSeconds(30),
                        false),
                new AssistantProperties.Chroma("http://localhost:8000", "ai_ticket_knowledge"),
                new AssistantProperties.Cors(List.of("http://localhost:5173")),
                AssistantProperties.Redis.defaults());
    }
}
