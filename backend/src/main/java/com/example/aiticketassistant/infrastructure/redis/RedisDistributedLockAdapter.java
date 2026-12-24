package com.example.aiticketassistant.infrastructure.redis;

import com.example.aiticketassistant.application.support.DistributedLockPort;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class RedisDistributedLockAdapter implements DistributedLockPort {
    private static final Logger log = LoggerFactory.getLogger(RedisDistributedLockAdapter.class);

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            """
            if redis.call('GET', KEYS[1]) == ARGV[1] then
                return redis.call('DEL', KEYS[1])
            else
                return 0
            end
            """,
            Long.class);

    private final StringRedisTemplate redisTemplate;
    private final AssistantProperties properties;
    private final Map<String, LocalLease> localLocks = new ConcurrentHashMap<>();

    public RedisDistributedLockAdapter(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            AssistantProperties properties) {
        this.redisTemplate = redisTemplateProvider.getIfAvailable();
        this.properties = properties;
    }

    @Override
    public Optional<LockHandle> tryAcquire(String resourceKey, Duration ttl) {
        String fullKey = properties.redis().prefix() + ":lock:" + resourceKey;
        String token = UUID.randomUUID().toString();
        Duration effectiveTtl = (ttl == null || ttl.isNegative() || ttl.isZero()) ? Duration.ofSeconds(10) : ttl;

        if (isRedisActive()) {
            try {
                Boolean acquired = redisTemplate.opsForValue().setIfAbsent(fullKey, token, effectiveTtl);
                return Boolean.TRUE.equals(acquired)
                        ? Optional.of(new LockHandle(fullKey, token))
                        : Optional.empty();
            } catch (Exception ex) {
                log.warn("Redis lock acquire degraded to local lock for {}: {}", fullKey, ex.getMessage());
            }
        }
        return acquireLocal(fullKey, token, effectiveTtl);
    }

    @Override
    public void release(LockHandle handle) {
        if (handle == null) {
            return;
        }
        releaseLocal(handle);
        if (isRedisActive()) {
            try {
                redisTemplate.execute(UNLOCK_SCRIPT, List.of(handle.fullKey()), handle.token());
            } catch (Exception ex) {
                log.warn("Redis lock release failed for {}: {}", handle.fullKey(), ex.getMessage());
            }
        }
    }

    private boolean isRedisActive() {
        return properties.redis().enabled() && redisTemplate != null;
    }

    private Optional<LockHandle> acquireLocal(String fullKey, String token, Duration ttl) {
        long now = System.currentTimeMillis();
        long expiresAt = now + ttl.toMillis();
        LocalLease created = new LocalLease(token, expiresAt);
        LocalLease current = localLocks.compute(fullKey, (k, existing) -> {
            if (existing == null || existing.expiresAtMillis() <= now) {
                return created;
            }
            return existing;
        });
        return current == created ? Optional.of(new LockHandle(fullKey, token)) : Optional.empty();
    }

    private void releaseLocal(LockHandle handle) {
        localLocks.computeIfPresent(handle.fullKey(), (k, existing) ->
                existing.token().equals(handle.token()) ? null : existing);
    }

    private record LocalLease(String token, long expiresAtMillis) {}
}
