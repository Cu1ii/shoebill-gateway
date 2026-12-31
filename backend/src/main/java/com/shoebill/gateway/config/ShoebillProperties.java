package com.shoebill.gateway.config;

import java.math.BigDecimal;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "shoebill")
public record ShoebillProperties(
        Instance instance,
        Security security,
        Redis redis,
        Pubsub pubsub,
        Ratelimiter ratelimiter,
        Upstream upstream,
        Scheduler scheduler,
        RecordWriter recordWriter,
        Rocketmq rocketmq,
        Grafana grafana
) {
    public record Instance(
            String id,
            @DefaultValue("") String ingressUrl
    ) {}

    public record Security(
            @DefaultValue("") String adminToken,
            String internalToken
    ) {}

    public record Redis(
            String address,
            @DefaultValue("") String password,
            @DefaultValue("0") int database,
            long timeout,
            long connectTimeout,
            int retryAttempts,
            long leaseTtlMs,
            long handoffLeaseMs,
            long heartbeatIntervalMs,
            long commandTimeoutGuardMs
    ) {}

    public record Pubsub(
            String configReloadChannel,
            String liteActiveChannel,
            long fingerprintFallbackSeconds
    ) {}

    public record Ratelimiter(
            BigDecimal defaultServiceQps,
            long defaultMaxExecSeconds,
            long defaultMaxWaitSeconds,
            long defaultUserQueueLimit,
            long nonCancellableHardCapSeconds,
            long starvationProtectSeconds,
            long starvationThresholdMs,
            long queueHeartbeatIntervalSeconds,
            long gcraRecoverUnusedTtlMs,
            long upstream429CooldownMs,
            BigDecimal upstream429Factor,
            BigDecimal upstream429MinFactor,
            long upstream429RecoverAfterMs,
            BigDecimal upstream429RecoverStep,
            int tokenizerMaxExactChars,
            BigDecimal tokenEstimateByteDivisor
    ) {}

    public record Upstream(
            long connectTimeoutMs,
            int ioExecutorThreads,
            int streamWriterThreads
    ) {}

    public record Scheduler(
            int admissionPoolSize,
            int callbackPoolSize,
            int heartbeatPoolSize
    ) {}

    public record RecordWriter(
            int queueCapacity,
            int batchSize,
            long gracefulShutdownSeconds
    ) {}

    public record Rocketmq(
            String endpoints,
            @DefaultValue("") String accessKey,
            @DefaultValue("") String secretKey,
            @DefaultValue("false") boolean enableSsl,
            String waitTopic,
            String waitTag,
            String waitProducerGroup,
            String waitConsumerGroup,
            String quotaTopic,
            String quotaTag,
            String quotaProducerGroup,
            String quotaConsumerGroup,
            @DefaultValue("true") boolean liteSelective,
            long idleUnsubscribeSeconds,
            @DefaultValue("topic_ratelimit_verify") String verifyTopic,
            @DefaultValue("cg_verify_ratelimit_verify_enqueue") String verifyConsumerGroup
    ) {}

    public record Grafana(
            @DefaultValue("") String embedUrl,
            @DefaultValue("") String quotaEmbedUrl
    ) {}
}
