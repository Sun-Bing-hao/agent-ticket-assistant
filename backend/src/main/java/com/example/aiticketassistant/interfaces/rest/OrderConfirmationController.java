package com.example.aiticketassistant.interfaces.rest;

import com.example.aiticketassistant.application.order.ConfirmOrderRequest;
import com.example.aiticketassistant.application.order.ConfirmOrderService;
import com.example.aiticketassistant.application.order.OrderCreationResult;
import com.example.aiticketassistant.application.support.BlockingExecutor;
import com.example.aiticketassistant.application.support.DistributedLockPort;
import com.example.aiticketassistant.domain.shared.ConflictException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@Validated
@RestController
@RequestMapping("/assistant/order-confirmations")
public class OrderConfirmationController {
    private static final Duration CONFIRMATION_LOCK_TTL = Duration.ofSeconds(15);
    private static final DistributedLockPort ALWAYS_ALLOW_LOCK = new DistributedLockPort() {
        @Override
        public Optional<LockHandle> tryAcquire(String resourceKey, Duration ttl) {
            return Optional.of(new LockHandle(resourceKey, "noop"));
        }

        @Override
        public void release(LockHandle handle) {}
    };

    private final ConfirmOrderService confirmOrderService;
    private final BlockingExecutor blockingExecutor;
    private final DistributedLockPort distributedLock;

    public OrderConfirmationController(ConfirmOrderService confirmOrderService, BlockingExecutor blockingExecutor) {
        this(confirmOrderService, blockingExecutor, ALWAYS_ALLOW_LOCK);
    }

    @Autowired
    public OrderConfirmationController(
            ConfirmOrderService confirmOrderService,
            BlockingExecutor blockingExecutor,
            DistributedLockPort distributedLock) {
        this.confirmOrderService = confirmOrderService;
        this.blockingExecutor = blockingExecutor;
        this.distributedLock = distributedLock == null ? ALWAYS_ALLOW_LOCK : distributedLock;
    }

    @PostMapping("/{id}/confirm")
    public Mono<OrderCreationResult> confirm(
            @PathVariable @NotBlank(message = "confirmationId must not be blank") String id,
            @Valid @RequestBody ConfirmOrderRequest request) {
        return blockingExecutor.execute(() -> withConfirmationLock(id, () -> confirmOrderService.confirm(id, request)));
    }

    @PostMapping("/{id}/cancel")
    public Mono<Map<String, Object>> cancel(
            @PathVariable @NotBlank(message = "confirmationId must not be blank") String id,
            @Valid @RequestBody ConfirmOrderRequest request) {
        return blockingExecutor.execute(() -> withConfirmationLock(id, () -> confirmOrderService.cancel(id, request)));
    }

    /**
     * Acquires the distributed mutex BEFORE entering @Transactional and releases it
     * via Lua AFTER transaction commit, preventing pre-commit lock release race conditions.
     */
    private <T> T withConfirmationLock(String confirmationId, Callable<T> action) throws Exception {
        DistributedLockPort.LockHandle handle = distributedLock
                .tryAcquire("order-confirm:" + confirmationId.trim(), CONFIRMATION_LOCK_TTL)
                .orElseThrow(() -> new ConflictException("订单确认正在处理中，请勿重复提交"));
        try {
            return action.call();
        } finally {
            distributedLock.release(handle);
        }
    }
}
