package com.example.aiticketassistant.infrastructure.redis;

import com.example.aiticketassistant.application.support.RateLimiterPort;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class RedisSlidingWindowRateLimiter implements RateLimiterPort {
    private static final Logger log = LoggerFactory.getLogger(RedisSlidingWindowRateLimiter.class);

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> SLIDING_WINDOW_SCRIPT = new DefaultRedisScript<>(
            """
            local key = KEYS[1]
            local now = tonumber(ARGV[1])
            local windowMs = tonumber(ARGV[2])
            local maxReq = tonumber(ARGV[3])
            local member = ARGV[4]
            local windowStart = now - windowMs

            redis.call('ZREMRANGEBYSCORE', key, '-inf', windowStart)
            local current = redis.call('ZCARD', key)
            if current >= maxReq then
                local oldest = redis.call('ZRANGE', key, 0, 0, 'WITHSCORES')
                local retryMs = windowMs
                if oldest ~= nil and #oldest >= 2 then
                    retryMs = math.max(1000, tonumber(oldest[2]) + windowMs - now)
                end
                return {0, 0, math.ceil(retryMs / 1000)}
            end

            redis.call('ZADD', key, now, member)
            redis.call('PEXPIRE', key, windowMs)
            return {1, maxReq - current - 1, 0}
            """,
            List.class);

    private final StringRedisTemplate redisTemplate;
    private final AssistantProperties properties;
    private final Map<String, Deque<Long>> localWindows = new ConcurrentHashMap<>();

    public RedisSlidingWindowRateLimiter(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            AssistantProperties properties) {
        this.redisTemplate = redisTemplateProvider.getIfAvailable();
        this.properties = properties;
    }

    @Override
    public RateLimitDecision check(String scope, String subject, int maxRequests, Duration window) {
        int effectiveMax = Math.max(1, maxRequests);
        Duration effectiveWindow = (window == null || window.isZero() || window.isNegative())
                ? Duration.ofMinutes(1)
                : window;
        String safeSubject = (subject == null || subject.isBlank()) ? "anonymous" : subject.trim();
        String key = properties.redis().prefix() + ":rl:" + scope + ":" + safeSubject;
        long now = System.currentTimeMillis();

        if (isRedisActive()) {
            try {
                String member = now + "-" + UUID.randomUUID().toString().substring(0, 8);
                List<?> result = redisTemplate.execute(
                        SLIDING_WINDOW_SCRIPT,
                        List.of(key),
                        String.valueOf(now),
                        String.valueOf(effectiveWindow.toMillis()),
                        String.valueOf(effectiveMax),
                        member);
                if (result != null && result.size() >= 3) {
                    boolean allowed = ((Number) result.get(0)).intValue() == 1;
                    int remaining = ((Number) result.get(1)).intValue();
                    long retryAfter = ((Number) result.get(2)).longValue();
                    return new RateLimitDecision(allowed, remaining, retryAfter);
                }
            } catch (Exception ex) {
                log.warn("Redis rate limiter degraded to local window for {}: {}", key, ex.getMessage());
            }
        }
        return checkLocal(key, now, effectiveMax, effectiveWindow.toMillis());
    }

    private boolean isRedisActive() {
        return properties.redis().enabled() && redisTemplate != null;
    }

    private RateLimitDecision checkLocal(String key, long now, int maxRequests, long windowMs) {
        Deque<Long> timestamps = localWindows.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (timestamps) {
            long cutoff = now - windowMs;
            while (!timestamps.isEmpty() && timestamps.peekFirst() <= cutoff) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxRequests) {
                long oldest = timestamps.peekFirst() == null ? now : timestamps.peekFirst();
                long retryAfterSec = Math.max(1L, (oldest + windowMs - now + 999L) / 1000L);
                return new RateLimitDecision(false, 0, retryAfterSec);
            }
            timestamps.addLast(now);
            return new RateLimitDecision(true, maxRequests - timestamps.size(), 0L);
        }
    }
}
