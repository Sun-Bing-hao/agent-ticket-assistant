package com.example.aiticketassistant.infrastructure.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "assistant")
public record AssistantProperties(Ai ai, Chroma chroma, Cors cors, Redis redis) {
    public AssistantProperties {
        if (redis == null) {
            redis = Redis.defaults();
        }
    }

    public record Ai(
            String provider,
            String anthropicApiKey,
            String qwenApiKey,
            String deepseekApiKey,
            String deepseekBaseUrl,
            String deepseekModel,
            String model,
            String qwenModel,
            long maxTokens,
            Duration timeout,
            boolean enableRealClient) {
        public boolean hasApiKey() {
            return isConfiguredKey(anthropicApiKey);
        }

        public boolean hasQwenApiKey() {
            return isConfiguredKey(qwenApiKey);
        }

        public boolean hasDeepseekApiKey() {
            return isConfiguredKey(deepseekApiKey);
        }

        public static boolean isConfiguredKey(String key) {
            return key != null && !key.isBlank() && !key.trim().startsWith("replace-with-");
        }
    }

    public record Chroma(String baseUrl, String collection) {}

    public record Cors(List<String> allowedOrigins) {}

    public record Redis(
            boolean enabled,
            String keyPrefix,
            Duration sessionTtl,
            int sessionMaxTurns,
            int rateLimitMaxRequests,
            Duration rateLimitWindow,
            Duration productCacheTtl) {
        public static Redis defaults() {
            return new Redis(
                    true,
                    "ata",
                    Duration.ofMinutes(30),
                    5,
                    15,
                    Duration.ofMinutes(1),
                    Duration.ofMinutes(10));
        }

        public String prefix() {
            return (keyPrefix == null || keyPrefix.isBlank()) ? "ata" : keyPrefix.trim();
        }
    }
}
