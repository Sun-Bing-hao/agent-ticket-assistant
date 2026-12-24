package com.example.aiticketassistant.application.support;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.Callable;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * Isolates blocking JDBC/JPA transactions and synchronous HTTP calls from
 * Reactor Netty's non-blocking EventLoop threads onto a bounded elastic worker pool.
 */
@Component
public class BlockingExecutor {
    private final Scheduler scheduler;

    public BlockingExecutor() {
        this(Schedulers.boundedElastic());
    }

    public BlockingExecutor(Scheduler scheduler) {
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
    }

    public <T> Mono<T> execute(Callable<T> blockingTask) {
        Objects.requireNonNull(blockingTask, "blockingTask must not be null");
        return Mono.fromCallable(() -> {
                    if (Schedulers.isInNonBlockingThread()) {
                        throw new IllegalStateException(
                                "Blocking operation leaked onto non-blocking thread: " + Thread.currentThread().getName());
                    }
                    return blockingTask.call();
                })
                .subscribeOn(scheduler);
    }

    public <T> Mono<T> execute(Callable<T> blockingTask, Duration timeout) {
        return execute(blockingTask).timeout(Objects.requireNonNull(timeout, "timeout must not be null"));
    }
}
