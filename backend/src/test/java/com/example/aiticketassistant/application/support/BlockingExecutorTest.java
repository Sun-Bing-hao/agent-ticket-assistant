package com.example.aiticketassistant.application.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.scheduler.Schedulers;
import reactor.test.StepVerifier;

class BlockingExecutorTest {
    @Test
    void hopsOffNonBlockingThreadOntoBoundedElastic() {
        BlockingExecutor executor = new BlockingExecutor();
        AtomicBoolean ranInNonBlocking = new AtomicBoolean(true);
        AtomicReference<String> workerThreadName = new AtomicReference<>();

        StepVerifier.create(executor.execute(() -> {
                    ranInNonBlocking.set(Schedulers.isInNonBlockingThread());
                    workerThreadName.set(Thread.currentThread().getName());
                    return "ok";
                }).subscribeOn(Schedulers.parallel()))
                .expectNext("ok")
                .verifyComplete();

        assertThat(ranInNonBlocking.get()).isFalse();
        assertThat(workerThreadName.get()).contains("boundedElastic");
    }

    @Test
    void failsFastIfMisconfiguredWithNonBlockingScheduler() {
        BlockingExecutor misconfigured = new BlockingExecutor(Schedulers.parallel());

        StepVerifier.create(misconfigured.execute(() -> "should-fail"))
                .expectErrorSatisfies(ex -> assertThat(ex)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("leaked onto non-blocking thread"))
                .verify();
    }
}
