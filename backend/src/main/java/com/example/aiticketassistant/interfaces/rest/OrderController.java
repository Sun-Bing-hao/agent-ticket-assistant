package com.example.aiticketassistant.interfaces.rest;

import com.example.aiticketassistant.application.support.BlockingExecutor;
import com.example.aiticketassistant.domain.order.Order;
import com.example.aiticketassistant.domain.order.OrderRepository;
import com.example.aiticketassistant.domain.shared.NotFoundException;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@Validated
@RestController
@RequestMapping("/orders")
public class OrderController {
    private final OrderRepository repository;
    private final BlockingExecutor blockingExecutor;

    public OrderController(OrderRepository repository, BlockingExecutor blockingExecutor) {
        this.repository = repository;
        this.blockingExecutor = blockingExecutor;
    }

    @GetMapping
    public Mono<Map<String, Object>> list(
            @RequestParam(defaultValue = "CUST-1001") @NotBlank(message = "customerId must not be blank") String customerId) {
        return blockingExecutor.execute(() -> Map.of("orders", repository.findRecentByCustomerId(customerId, 20).stream()
                .map(this::toDto)
                .toList()));
    }

    @GetMapping("/{orderNo}")
    public Mono<Map<String, Object>> get(@PathVariable @NotBlank(message = "orderNo must not be blank") String orderNo) {
        return blockingExecutor.execute(() -> {
            Order order = repository.findByOrderNo(orderNo)
                    .orElseThrow(() -> new NotFoundException("Order not found: " + orderNo));
            return toDto(order);
        });
    }

    private Map<String, Object> toDto(Order order) {
        return Map.of(
                "orderNo", order.orderNo(),
                "customerId", order.customerId(),
                "amount", order.amount(),
                "orderStatus", order.orderStatus(),
                "paymentStatus", order.paymentStatus(),
                "businessSummary", order.aiBusinessSummary());
    }
}
