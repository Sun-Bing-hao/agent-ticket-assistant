package com.example.aiticketassistant.infrastructure.redis;

import com.example.aiticketassistant.domain.catalog.Product;
import com.example.aiticketassistant.domain.catalog.ProductInventory;
import com.example.aiticketassistant.domain.catalog.ProductRepository;
import com.example.aiticketassistant.infrastructure.config.AssistantProperties;
import com.example.aiticketassistant.infrastructure.repository.JpaProductRepository;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

/**
 * Cache-Aside decorator for ProductRepository with randomized TTL jitter
 * (anti-avalanche) and short-TTL null sentinel caching (anti-penetration).
 */
@Primary
@Repository
public class CachedProductRepository implements ProductRepository {
    private static final Logger log = LoggerFactory.getLogger(CachedProductRepository.class);
    private static final String NULL_SENTINEL = "__NULL__";
    private static final Duration NULL_CACHE_TTL = Duration.ofSeconds(60);
    private static final TypeReference<List<Product>> PRODUCT_LIST_TYPE = new TypeReference<>() {};

    private final JpaProductRepository delegate;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final AssistantProperties properties;

    public CachedProductRepository(
            JpaProductRepository delegate,
            ObjectProvider<StringRedisTemplate> redisTemplateProvider,
            ObjectMapper objectMapper,
            AssistantProperties properties) {
        this.delegate = delegate;
        this.redisTemplate = redisTemplateProvider.getIfAvailable();
        this.objectMapper = objectMapper;
        this.properties = properties;
    }

    @Override
    public Optional<Product> findById(String id) {
        if (id == null || id.isBlank() || !isRedisActive()) {
            return delegate.findById(id);
        }
        String key = productKey(id);
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if (NULL_SENTINEL.equals(cached)) {
                return Optional.empty();
            }
            if (cached != null && !cached.isBlank()) {
                return Optional.of(objectMapper.readValue(cached, Product.class));
            }
        } catch (Exception ex) {
            log.warn("Redis product cache read failed for {}: {}", key, ex.getMessage());
        }

        Optional<Product> loaded = delegate.findById(id);
        try {
            if (loaded.isPresent()) {
                redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(loaded.get()), jitteredTtl());
            } else {
                redisTemplate.opsForValue().set(key, NULL_SENTINEL, NULL_CACHE_TTL);
            }
        } catch (Exception ex) {
            log.warn("Redis product cache write failed for {}: {}", key, ex.getMessage());
        }
        return loaded;
    }

    @Override
    public List<Product> findActiveProducts() {
        if (!isRedisActive()) {
            return delegate.findActiveProducts();
        }
        String key = activeProductsKey();
        try {
            String cached = redisTemplate.opsForValue().get(key);
            if (cached != null && !cached.isBlank()) {
                return objectMapper.readValue(cached, PRODUCT_LIST_TYPE);
            }
        } catch (Exception ex) {
            log.warn("Redis active products cache read failed: {}", ex.getMessage());
        }

        List<Product> products = delegate.findActiveProducts();
        try {
            redisTemplate.opsForValue().set(key, objectMapper.writeValueAsString(products), jitteredTtl());
        } catch (Exception ex) {
            log.warn("Redis active products cache write failed: {}", ex.getMessage());
        }
        return products;
    }

    @Override
    public Optional<ProductInventory> findInventory(String productId) {
        return delegate.findInventory(productId);
    }

    @Override
    public ProductInventory saveInventory(ProductInventory inventory) {
        return delegate.saveInventory(inventory);
    }

    private boolean isRedisActive() {
        return properties.redis().enabled() && redisTemplate != null;
    }

    private String activeProductsKey() {
        return properties.redis().prefix() + ":cache:products:active";
    }

    private String productKey(String id) {
        return properties.redis().prefix() + ":cache:product:" + id.trim();
    }

    private Duration jitteredTtl() {
        Duration base = properties.redis().productCacheTtl();
        long baseSeconds = (base == null || base.isZero() || base.isNegative()) ? 600L : base.toSeconds();
        long jitterSeconds = ThreadLocalRandom.current().nextLong(0L, 121L);
        return Duration.ofSeconds(baseSeconds + jitterSeconds);
    }
}
