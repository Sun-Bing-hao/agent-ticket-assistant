package com.example.aiticketassistant.infrastructure.redis;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.aiticketassistant.application.memory.ConversationTurn;
import com.example.aiticketassistant.application.support.DistributedLockPort;
import com.example.aiticketassistant.application.support.RateLimiterPort;
import com.example.aiticketassistant.domain.catalog.Product;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import com.example.aiticketassistant.infrastructure.repository.JpaProductRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

class RedisComponentsTest {
    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    @Test
    void conversationMemoryDegradesGracefullyAndTrimsWindowWhenRedisUnavailable() {
        StringRedisTemplate brokenRedis = mock(StringRedisTemplate.class);
        when(brokenRedis.execute(any(RedisScript.class), anyList(), any(), any(), any(), any()))
                .thenThrow(new RedisConnectionFailureException("connection refused"));
        when(brokenRedis.opsForList()).thenThrow(new RedisConnectionFailureException("connection refused"));

        AssistantProperties props = propertiesWithRedis(true, 2, 3);
        RedisConversationMemoryAdapter adapter = new RedisConversationMemoryAdapter(providerOf(brokenRedis), objectMapper, props);

        adapter.appendExchange("s1", ConversationTurn.user("q1", null, null), ConversationTurn.assistant("a1", "DIRECT", "CLOTH-TEE-001", null));
        adapter.appendExchange("s1", ConversationTurn.user("q2", null, null), ConversationTurn.assistant("a2", "DIRECT", "CLOTH-COAT-009", null));
        adapter.appendExchange("s1", ConversationTurn.user("q3", null, null), ConversationTurn.assistant("a3", "DIRECT", "CLOTH-HOODIE-004", null));

        List<ConversationTurn> recent = adapter.recentMessages("s1", 10);
        // sessionMaxTurns=2 -> retains latest 4 messages (q2, a2, q3, a3)
        assertThat(recent).hasSize(4);
        assertThat(recent.get(0).content()).isEqualTo("q2");
        assertThat(recent.get(3).referencedProductId()).isEqualTo("CLOTH-HOODIE-004");
    }

    @Test
    void distributedLockPreventsConcurrentDuplicateAcquireAndVerifiesOwnerToken() {
        AssistantProperties props = propertiesWithRedis(false, 5, 15);
        RedisDistributedLockAdapter lock = new RedisDistributedLockAdapter(providerOf(null), props);

        Optional<DistributedLockPort.LockHandle> first = lock.tryAcquire("order-confirm:OCF-1", Duration.ofSeconds(10));
        Optional<DistributedLockPort.LockHandle> duplicate = lock.tryAcquire("order-confirm:OCF-1", Duration.ofSeconds(10));

        assertThat(first).isPresent();
        assertThat(duplicate).isEmpty();

        // Forged token must NOT release the lock held by first owner
        lock.release(new DistributedLockPort.LockHandle(first.get().fullKey(), "forged-token"));
        assertThat(lock.tryAcquire("order-confirm:OCF-1", Duration.ofSeconds(10))).isEmpty();

        // Legitimate owner token releases cleanly
        lock.release(first.get());
        assertThat(lock.tryAcquire("order-confirm:OCF-1", Duration.ofSeconds(10))).isPresent();
    }

    @Test
    void slidingWindowRateLimiterBlocksRequestsExceedingQuota() {
        AssistantProperties props = propertiesWithRedis(false, 5, 2);
        RedisSlidingWindowRateLimiter limiter = new RedisSlidingWindowRateLimiter(providerOf(null), props);

        RateLimiterPort.RateLimitDecision d1 = limiter.check("assistant-stream", "CUST-1001", 2, Duration.ofSeconds(30));
        RateLimiterPort.RateLimitDecision d2 = limiter.check("assistant-stream", "CUST-1001", 2, Duration.ofSeconds(30));
        RateLimiterPort.RateLimitDecision d3 = limiter.check("assistant-stream", "CUST-1001", 2, Duration.ofSeconds(30));

        assertThat(d1.allowed()).isTrue();
        assertThat(d1.remaining()).isEqualTo(1);
        assertThat(d2.allowed()).isTrue();
        assertThat(d2.remaining()).isEqualTo(0);
        assertThat(d3.allowed()).isFalse();
        assertThat(d3.retryAfterSeconds()).isGreaterThanOrEqualTo(1L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void cachedProductRepositoryUsesNullSentinelToPreventCachePenetration() {
        JpaProductRepository delegate = mock(JpaProductRepository.class);
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        ValueOperations<String, String> valueOps = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(valueOps);

        // First lookup: cache miss + DB miss -> caches __NULL__ sentinel
        when(valueOps.get("ata:cache:product:CLOTH-NOT-EXIST")).thenReturn(null, "__NULL__");
        when(delegate.findById("CLOTH-NOT-EXIST")).thenReturn(Optional.empty());

        CachedProductRepository repo = new CachedProductRepository(delegate, providerOf(redis), objectMapper, propertiesWithRedis(true, 5, 15));

        assertThat(repo.findById("CLOTH-NOT-EXIST")).isEmpty();
        verify(valueOps).set(eq("ata:cache:product:CLOTH-NOT-EXIST"), eq("__NULL__"), eq(Duration.ofSeconds(60)));

        // Second lookup: hits __NULL__ sentinel without hitting DB again
        assertThat(repo.findById("CLOTH-NOT-EXIST")).isEmpty();
        verify(delegate, times(1)).findById("CLOTH-NOT-EXIST");

        // Cache hit for valid product skips DB
        when(valueOps.get("ata:cache:product:CLOTH-COAT-009"))
                .thenReturn("{\"id\":\"CLOTH-COAT-009\",\"name\":\"羊毛混纺大衣\",\"price\":699.00,\"active\":true}");
        Optional<Product> cached = repo.findById("CLOTH-COAT-009");
        assertThat(cached).isPresent();
        assertThat(cached.get().price()).isEqualByComparingTo(new BigDecimal("699.00"));
        verify(delegate, never()).findById("CLOTH-COAT-009");
    }

    private static <T> ObjectProvider<T> providerOf(T instance) {
        return new ObjectProvider<>() {
            @Override
            public T getObject(Object... args) { return instance; }
            @Override
            public T getIfAvailable() { return instance; }
            @Override
            public T getIfUnique() { return instance; }
            @Override
            public T getObject() { return instance; }
        };
    }

    private static AssistantProperties propertiesWithRedis(boolean enabled, int maxTurns, int maxReq) {
        return new AssistantProperties(
                new AssistantProperties.Ai("fallback", "", "", "", "https://api.deepseek.com", "deepseek-chat", "claude", "qwen", 4096L, Duration.ofSeconds(30), false),
                new AssistantProperties.Chroma("http://localhost:8000", "col"),
                new AssistantProperties.Cors(List.of("http://localhost:5173")),
                new AssistantProperties.Redis(enabled, "ata", Duration.ofMinutes(30), maxTurns, maxReq, Duration.ofMinutes(1), Duration.ofMinutes(10)));
    }
}
