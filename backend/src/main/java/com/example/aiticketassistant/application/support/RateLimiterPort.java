package com.example.aiticketassistant.application.support;

import java.time.Duration;

public interface RateLimiterPort {
    RateLimitDecision check(String scope, String subject, int maxRequests, Duration window);

    record RateLimitDecision(boolean allowed, int remaining, long retryAfterSeconds) {}
}
