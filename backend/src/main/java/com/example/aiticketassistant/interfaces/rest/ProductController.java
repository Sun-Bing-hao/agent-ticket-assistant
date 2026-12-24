package com.example.aiticketassistant.interfaces.rest;

import com.example.aiticketassistant.application.support.BlockingExecutor;
import com.example.aiticketassistant.domain.catalog.ProductRepository;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/products")
public class ProductController {
    private final ProductRepository productRepository;
    private final BlockingExecutor blockingExecutor;

    public ProductController(ProductRepository productRepository, BlockingExecutor blockingExecutor) {
        this.productRepository = productRepository;
        this.blockingExecutor = blockingExecutor;
    }

    @GetMapping
    public Mono<Map<String, Object>> list() {
        return blockingExecutor.execute(() -> Map.of("products", productRepository.findActiveProducts().stream()
                .map(product -> Map.of(
                        "id", product.id(),
                        "name", product.name(),
                        "price", product.price()))
                .toList()));
    }
}
