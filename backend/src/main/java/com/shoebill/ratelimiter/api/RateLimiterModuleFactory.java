package com.shoebill.ratelimiter.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.ratelimiter.internal.RedissonRateLimiterFacade;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.rocketmq.client.apis.ClientException;
import org.redisson.api.RedissonClient;
import com.shoebill.ratelimiter.dto.RateLimiterRuntimeConfig;

/**
 * Public factory preserving Modulith package encapsulation of ratelimiter.internal.
 */
public final class RateLimiterModuleFactory {

    private RateLimiterModuleFactory() {
    }

    public static RateLimiterFacade create(
            RateLimiterRuntimeConfig config,
            RedissonClient redissonClient,
            PolicyLookup policyLookup,
            RateLimitMetricsSink metricsSink,
            Supplier<Set<String>> localActiveTopicSupplier,
            ObjectMapper objectMapper
    ) throws ClientException {
        return new RedissonRateLimiterFacade(
                config,
                redissonClient,
                policyLookup,
                metricsSink,
                localActiveTopicSupplier,
                objectMapper
        );
    }
}
