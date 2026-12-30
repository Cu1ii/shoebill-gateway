package com.shoebill.ratelimiter;

import com.google.common.util.concurrent.RateLimiter;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

public class ServiceQpsGuard {

    private final AtomicReference<BigDecimal> currentQps;
    private final RateLimiter rateLimiter;

    public ServiceQpsGuard(BigDecimal initialQps) {
        BigDecimal validated = validatePositive(initialQps);
        this.currentQps = new AtomicReference<>(validated);
        this.rateLimiter = RateLimiter.create(validated.doubleValue());
    }

    public BigDecimal getCurrentQps() {
        return currentQps.get();
    }

    public void updateQps(BigDecimal nextQps) {
        BigDecimal validated = validatePositive(nextQps);
        BigDecimal previous = currentQps.get();
        if (previous.compareTo(validated) == 0) {
            return;
        }
        currentQps.set(validated);
        rateLimiter.setRate(validated.doubleValue());
    }

    public boolean tryAcquire() {
        return rateLimiter.tryAcquire();
    }

    private static BigDecimal validatePositive(BigDecimal value) {
        Objects.requireNonNull(value, "service QPS must not be null");
        if (value.compareTo(BigDecimal.ONE) < 0) {
            throw new IllegalArgumentException("service QPS must be >= 1");
        }
        return value;
    }
}
