package com.example.aiticketassistant.infrastructure.redis;

import com.example.aiticketassistant.application.memory.ConversationMemoryPort;
import com.example.aiticketassistant.application.memory.ConversationTurn;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class RedisConversationMemoryAdapter implements ConversationMemoryPort {
    private static final Logger log = LoggerFactory.getLogger(RedisConversationMemoryAdapter.class);
    private static final int MAX_LOCAL_SESSIONS = 256;

    private static final DefaultRedisScript<Long> APPEND_TRIM_EXPIRE_SCRIPT = new DefaultRedisScript<>(
            """
            redis.call('RPUSH', KEYS[1], ARGV[1], ARGV[2])
            redis.call('LTRIM', KEYS[1], -tonumber(ARGV[3]), -1)
            redis.call('PEXPIRE', KEYS[1], tonumber(ARGV[4]))
            return redis.call('LLEN', KEYS[1])
            """,
            Long.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final AssistantProperties properties;
    private final Map<String, Deque<ConversationTurn>> localFallback = new ConcurrentHashMap<>();

    public RedisConversationMemoryAdapter(
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper,
            AssistantProperties properties) {
        this.redisTemplate = redisTemplateProvider.getIfAvailable();
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public List<ConversationTurn> recentMessages(String sessionId, int maxMessages) {
        if (sessionId == null || sessionId.isBlank() || maxMessages <= 0) {
            return List.of();
        }
        int limit = Math.min(maxMessages, maxStoredMessages());
        if (isRedisActive()) {
            try {
                List<String> rawList = redisTemplate.opsForList().range(sessionKey(sessionId), -limit, -1);
                if (rawList == null || rawList.isEmpty()) {
                    return List.of();
                }
                List<ConversationTurn> turns = new ArrayList<>(rawList.size());
                for (String raw : rawList) {
                    turns.add(objectMapper.readValue(raw, ConversationTurn.class));
                }
                return turns;
            } catch (Exception ex) {
                log.warn("Redis session read degraded to local memory for session {}: {}", sessionId, ex.getMessage());
            }
        }
        return readLocal(sessionId, limit);
    }

    @Override
    public void appendExchange(String sessionId, ConversationTurn userTurn, ConversationTurn assistantTurn) {
        if (sessionId == null || sessionId.isBlank() || userTurn == null || assistantTurn == null) {
            return;
        }
        int maxMessages = maxStoredMessages();
        Duration ttl = sessionTtl();
        if (isRedisActive()) {
            try {
                String userJson = objectMapper.writeValueAsString(userTurn);
                String assistantJson = objectMapper.writeValueAsString(assistantTurn);
                redisTemplate.execute(
                        APPEND_TRIM_EXPIRE_SCRIPT,
                        List.of(sessionKey(sessionId)),
                        userJson,
                        assistantJson,
                        String.valueOf(maxMessages),
                        String.valueOf(ttl.toMillis()));
                return;
            } catch (Exception ex) {
                log.warn("Redis session write degraded to local memory for session {}: {}", sessionId, ex.getMessage());
            }
        }
        appendLocal(sessionId, userTurn, assistantTurn, maxMessages);
    }

    @Override
    public void clear(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            return;
        }
        localFallback.remove(sessionId);
        if (isRedisActive()) {
            try {
                redisTemplate.delete(sessionKey(sessionId));
            } catch (Exception ex) {
                log.warn("Redis session delete ignored for session {}: {}", sessionId, ex.getMessage());
            }
        }
    }

    private String sessionKey(String sessionId) {
        return properties.redis().prefix() + ":session:" + sessionId.trim() + ":turns";
    }

    private boolean isRedisActive() {
        return properties.redis().enabled() && redisTemplate != null;
    }

    private int maxStoredMessages() {
        int turns = Math.max(1, properties.redis().sessionMaxTurns());
        return turns * 2;
    }

    private Duration sessionTtl() {
        Duration configured = properties.redis().sessionTtl();
        return (configured == null || configured.isZero() || configured.isNegative())
                ? Duration.ofMinutes(30)
                : configured;
    }

    private List<ConversationTurn> readLocal(String sessionId, int limit) {
        Deque<ConversationTurn> deque = localFallback.get(sessionId);
        if (deque == null) {
            return List.of();
        }
        synchronized (deque) {
            List<ConversationTurn> all = new ArrayList<>(deque);
            int from = Math.max(0, all.size() - limit);
            return List.copyOf(all.subList(from, all.size()));
        }
    }

    private void appendLocal(String sessionId, ConversationTurn userTurn, ConversationTurn assistantTurn, int maxMessages) {
        if (localFallback.size() >= MAX_LOCAL_SESSIONS && !localFallback.containsKey(sessionId)) {
            localFallback.keySet().stream().findFirst().ifPresent(localFallback::remove);
        }
        Deque<ConversationTurn> deque = localFallback.computeIfAbsent(sessionId, k -> new ArrayDeque<>());
        synchronized (deque) {
            deque.addLast(userTurn);
            deque.addLast(assistantTurn);
            while (deque.size() > maxMessages) {
                deque.removeFirst();
            }
        }
    }
}
