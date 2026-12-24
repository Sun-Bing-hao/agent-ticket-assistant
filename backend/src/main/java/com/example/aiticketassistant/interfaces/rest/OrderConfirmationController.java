package com.example.aiticketassistant.interfaces.rest;

import com.example.aiticketassistant.application.order.ConfirmOrderRequest;
import com.example.aiticketassistant.application.order.ConfirmOrderService;
import com.example.aiticketassistant.application.order.OrderCreationResult;
import com.example.aiticketassistant.application.support.BlockingExecutor;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.Map;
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
    private final ConfirmOrderService confirmOrderService;
    private final BlockingExecutor blockingExecutor;

    public OrderConfirmationController(ConfirmOrderService confirmOrderService, BlockingExecutor blockingExecutor) {
        this.confirmOrderService = confirmOrderService;
        this.blockingExecutor = blockingExecutor;
    }

    @PostMapping("/{id}/confirm")
    public Mono<OrderCreationResult> confirm(
            @PathVariable @NotBlank(message = "confirmationId must not be blank") String id,
            @Valid @RequestBody ConfirmOrderRequest request) {
        return blockingExecutor.execute(() -> confirmOrderService.confirm(id, request));
    }

    @PostMapping("/{id}/cancel")
    public Mono<Map<String, Object>> cancel(
            @PathVariable @NotBlank(message = "confirmationId must not be blank") String id,
            @Valid @RequestBody ConfirmOrderRequest request) {
        return blockingExecutor.execute(() -> confirmOrderService.cancel(id, request));
    }
}
