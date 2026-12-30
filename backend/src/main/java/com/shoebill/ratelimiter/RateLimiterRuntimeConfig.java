package com.shoebill.ratelimiter;

import java.math.BigDecimal;
import java.util.Objects;

public record RateLimiterRuntimeConfig(
        String instanceId,
        String internalToken,
        long leaseTtlMs,
        long handoffLeaseMs,
        long heartbeatIntervalMs,
        long upstream429CooldownMs,
        BigDecimal upstream429Factor,
        BigDecimal upstream429MinFactor,
        long upstream429RecoverAfterMs,
        BigDecimal upstream429RecoverStep,
        String liteActiveChannel,
        String rocketmqEndpoints,
        String rocketmqAccessKey,
        String rocketmqSecretKey,
        boolean rocketmqEnableSsl,
        String waitTopic,
        String waitTag,
        String waitConsumerGroup,
        String quotaTopic,
        String quotaTag,
        boolean liteSelective,
        long idleUnsubscribeSeconds
) {
    public RateLimiterRuntimeConfig {
        Objects.requireNonNull(instanceId, "instanceId must not be null");
        Objects.requireNonNull(internalToken, "internalToken must not be null");
        Objects.requireNonNull(rocketmqEndpoints, "rocketmqEndpoints must not be null");
    }
}
