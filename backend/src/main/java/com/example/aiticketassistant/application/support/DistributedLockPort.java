package com.example.aiticketassistant.application.support;

import java.time.Duration;
import java.util.Optional;

public interface DistributedLockPort {
    Optional<LockHandle> tryAcquire(String resourceKey, Duration ttl);

    void release(LockHandle handle);

    record LockHandle(String fullKey, String token) {}
}
