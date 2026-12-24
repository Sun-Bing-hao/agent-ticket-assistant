package com.example.aiticketassistant.infrastructure.ai.deepseek;

import com.example.aiticketassistant.application.agent.AiClientPort;
import com.example.aiticketassistant.application.agent.AiRequest;
import com.example.aiticketassistant.application.agent.AiResponse;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;

@Component
@ConditionalOnProperty(prefix = "assistant.ai", name = "provider", havingValue = "deepseek")
public class DeepSeekAiClientAdapter implements AiClientPort {
    private static final Logger log = LoggerFactory.getLogger(DeepSeekAiClientAdapter.class);
    private static final String DEFAULT_BASE_URL = "https://api.deepseek.com";
    private static final String DEFAULT_MODEL = "deepseek-chat";
    private static final long MAX_DEEPSEEK_OUTPUT_TOKENS = 8192L;

    private final AssistantProperties properties;
    private final WebClient webClient;

    public DeepSeekAiClientAdapter(AssistantProperties properties, WebClient.Builder builder) {
        this.properties = properties;
        this.webClient = builder.build();
    }

    @Override
    public AiResponse complete(AiRequest request) {
        String apiKey = resolveApiKey();
        if (!AssistantProperties.Ai.isConfiguredKey(apiKey)) {
            log.warn("DeepSeek API key is not configured for agent {}; falling back.", request.agentName());
            if (request.expectJson()) {
                return AiResponse.fallback(fallbackFor(request));
            }
            return AiResponse.fallback("DeepSeek API Key 未配置或仍为占位符，请先在 .env 中填入有效的 DEEPSEEK_API_KEY。");
        }

        String model = resolveModel();
        String endpoint = resolveChatCompletionsUrl();
        long maxTokens = resolveMaxTokens();
        Duration timeout = resolveTimeout();

        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", model);
            body.put("messages", List.of(
                    Map.of("role", "system", "content", request.systemPrompt()),
                    Map.of("role", "user", "content", request.userPrompt())));
            body.put("temperature", request.expectJson() ? 0.1 : 0.3);
            body.put("max_tokens", maxTokens);
            if (request.expectJson()) {
                body.put("response_format", Map.of("type", "json_object"));
            }

            DeepSeekChatResponse response = webClient.post()
                    .uri(endpoint)
                    .header("Authorization", "Bearer " + apiKey.trim())
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(DeepSeekChatResponse.class)
                    .block(timeout);

            String text = response == null || response.choices() == null || response.choices().isEmpty()
                    || response.choices().get(0).message() == null
                    ? ""
                    : response.choices().get(0).message().content();
            return new AiResponse(text == null ? "" : text, Map.of("model", model, "provider", "deepseek"), false);
        } catch (WebClientResponseException ex) {
            log.warn("DeepSeek API HTTP {} for agent {}: {}",
                    ex.getStatusCode().value(), request.agentName(), ex.getResponseBodyAsString());
            return AiResponse.fallback(fallbackFor(request));
        } catch (Exception ex) {
            log.warn("DeepSeek API call failed for agent {}: {}", request.agentName(), ex.getMessage());
            return AiResponse.fallback(fallbackFor(request));
        }
    }

    String resolveChatCompletionsUrl() {
        String raw = properties.ai() == null ? null : properties.ai().deepseekBaseUrl();
        String base = (raw == null || raw.isBlank()) ? DEFAULT_BASE_URL : raw.trim().replaceAll("/+$", "");
        if (base.endsWith("/chat/completions")) {
            return base;
        }
        return base + "/chat/completions";
    }

    private String resolveApiKey() {
        if (properties.ai() != null && properties.ai().hasDeepseekApiKey()) {
            return properties.ai().deepseekApiKey();
        }
        return System.getenv("DEEPSEEK_API_KEY");
    }

    private String resolveModel() {
        String raw = properties.ai() == null ? null : properties.ai().deepseekModel();
        return (raw == null || raw.isBlank()) ? DEFAULT_MODEL : raw.trim();
    }

    private long resolveMaxTokens() {
        long configured = properties.ai() == null ? 4096L : properties.ai().maxTokens();
        if (configured <= 0) {
            return 4096L;
        }
        return Math.min(configured, MAX_DEEPSEEK_OUTPUT_TOKENS);
    }

    private Duration resolveTimeout() {
        Duration configured = properties.ai() == null ? null : properties.ai().timeout();
        long seconds = configured == null ? 30L : Math.max(10L, configured.toSeconds());
        return Duration.ofSeconds(seconds);
    }

    private String fallbackFor(AiRequest request) {
        if (request.expectJson()) {
            return "{\"intent\":\"GENERAL_SUPPORT\",\"title\":\"智能客服咨询\",\"priority\":\"MEDIUM\",\"confidence\":0.3,\"tool_calls\":[]}";
        }
        return "DeepSeek API 当前不可用，系统已降级到本地规则链路。";
    }

    public record DeepSeekChatResponse(List<Choice> choices) {}

    public record Choice(Message message) {}

    public record Message(String content) {}
}
