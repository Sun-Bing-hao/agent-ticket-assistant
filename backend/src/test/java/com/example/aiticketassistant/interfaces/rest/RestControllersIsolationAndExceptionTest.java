package com.example.aiticketassistant.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.aiticketassistant.application.order.ConfirmOrderRequest;
import com.example.aiticketassistant.application.order.ConfirmOrderService;
import com.example.aiticketassistant.application.order.OrderCreationResult;
import com.example.aiticketassistant.application.query.SearchKnowledgeQueryHandler;
import com.example.aiticketassistant.application.support.BlockingExecutor;
import com.example.aiticketassistant.domain.catalog.Product;
import com.example.aiticketassistant.domain.catalog.ProductRepository;
import com.example.aiticketassistant.domain.order.OrderRepository;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.scheduler.Schedulers;

class RestControllersIsolationAndExceptionTest {
    private ProductRepository productRepository;
    private OrderRepository orderRepository;
    private ConfirmOrderService confirmOrderService;
    private SearchKnowledgeQueryHandler knowledgeHandler;
    private WebTestClient webTestClient;
    private GlobalExceptionHandler exceptionHandler;

    @BeforeEach
    void setUp() {
        productRepository = mock(ProductRepository.class);
        orderRepository = mock(OrderRepository.class);
        confirmOrderService = mock(ConfirmOrderService.class);
        knowledgeHandler = mock(SearchKnowledgeQueryHandler.class);
        BlockingExecutor blockingExecutor = new BlockingExecutor();
        exceptionHandler = new GlobalExceptionHandler();

        LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean();
        validator.afterPropertiesSet();

        webTestClient = WebTestClient.bindToController(
                        new ProductController(productRepository, blockingExecutor),
                        new OrderController(orderRepository, blockingExecutor),
                        new OrderConfirmationController(confirmOrderService, blockingExecutor),
                        new KnowledgeController(knowledgeHandler, blockingExecutor))
                .controllerAdvice(exceptionHandler)
                .validator(validator)
                .build();
    }

    @Test
    void productControllerExecutesRepositoryOnBoundedElasticThread() {
        AtomicBoolean nonBlockingThread = new AtomicBoolean(true);
        when(productRepository.findActiveProducts()).thenAnswer(invocation -> {
            nonBlockingThread.set(Schedulers.isInNonBlockingThread());
            return List.of(new Product("CLOTH-TEE-001", "纯棉白T恤", new BigDecimal("99.00"), true));
        });

        webTestClient.get()
                .uri("/products")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.products[0].id").isEqualTo("CLOTH-TEE-001");

        assertThat(nonBlockingThread.get()).isFalse();
    }

    @Test
    void orderConfirmationRejectsBlankRequestBodyWith400ValidationError() {
        webTestClient.post()
                .uri("/assistant/order-confirmations/OCF-1001/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"customerId\":\"\",\"sessionId\":\"\"}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody()
                .jsonPath("$.code").isEqualTo("VALIDATION_ERROR")
                .jsonPath("$.message").value((String msg) -> {
                    assertThat(msg).contains("customerId");
                    assertThat(msg).contains("sessionId");
                });
    }

    @Test
    void orderConfirmationExecutesTransactionOffNonBlockingThread() {
        AtomicBoolean nonBlockingThread = new AtomicBoolean(true);
        when(confirmOrderService.confirm(eq("OCF-1001"), any(ConfirmOrderRequest.class))).thenAnswer(inv -> {
            nonBlockingThread.set(Schedulers.isInNonBlockingThread());
            return new OrderCreationResult(
                    "ORD-AI-0001",
                    "CREATED",
                    "PENDING_CONFIRMATION",
                    new BigDecimal("259.00"),
                    Map.of("productId", "CLOTH-HOODIE-004"),
                    "ok");
        });

        webTestClient.post()
                .uri("/assistant/order-confirmations/OCF-1001/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"customerId\":\"CUST-1001\",\"sessionId\":\"sess-1\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.orderNo").isEqualTo("ORD-AI-0001");

        assertThat(nonBlockingThread.get()).isFalse();
    }

    @Test
    void orderControllerMapsNotFoundExceptionTo404WithPath() {
        when(orderRepository.findByOrderNo("ORD-MISSING")).thenReturn(Optional.empty());

        webTestClient.get()
                .uri("/orders/ORD-MISSING")
                .exchange()
                .expectStatus().isNotFound()
                .expectBody()
                .jsonPath("$.code").isEqualTo("NOT_FOUND")
                .jsonPath("$.path").isEqualTo("/orders/ORD-MISSING");
    }

    @Test
    void responseStatusExceptionPreservesOriginalHttpStatusCode() {
        var entity = exceptionHandler.responseStatus(
                new ResponseStatusException(HttpStatus.METHOD_NOT_ALLOWED, "Method GET not supported"),
                null);

        assertThat(entity.getStatusCode()).isEqualTo(HttpStatus.METHOD_NOT_ALLOWED);
        assertThat(entity.getBody()).containsEntry("code", "HTTP_405");
    }

    @Test
    void orderConfirmationReturns409ConflictWhenDistributedLockBusy() {
        com.example.aiticketassistant.application.support.DistributedLockPort busyLock =
                new com.example.aiticketassistant.application.support.DistributedLockPort() {
                    @Override
                    public Optional<LockHandle> tryAcquire(String resourceKey, java.time.Duration ttl) {
                        return Optional.empty();
                    }

                    @Override
                    public void release(LockHandle handle) {}
                };
        WebTestClient lockedClient = WebTestClient.bindToController(
                        new OrderConfirmationController(confirmOrderService, new BlockingExecutor(), busyLock))
                .controllerAdvice(exceptionHandler)
                .build();

        lockedClient.post()
                .uri("/assistant/order-confirmations/OCF-1001/confirm")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"customerId\":\"CUST-1001\",\"sessionId\":\"sess-1\"}")
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.CONFLICT)
                .expectBody()
                .jsonPath("$.code").isEqualTo("CONFLICT");
    }

    @Test
    void rateLimitExceededMapsTo429WithRetryAfterHeader() {
        var entity = exceptionHandler.rateLimited(
                new com.example.aiticketassistant.domain.shared.RateLimitExceededException("Too many requests", 12L),
                null);

        assertThat(entity.getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(entity.getHeaders().getFirst("Retry-After")).isEqualTo("12");
        assertThat(entity.getBody()).containsEntry("code", "RATE_LIMITED").containsEntry("retryAfterSeconds", 12L);
    }
}
