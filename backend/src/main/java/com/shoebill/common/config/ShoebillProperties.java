package com.shoebill.common.config;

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
        Routing routing,
        Supplier supplier,
        Events events,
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
            String internalToken,
            String credentialEncryptionKey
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

    public record Routing(
            @DefaultValue("3") int maxAttempts,
            @DefaultValue("300") long affinityTtlSeconds
    ) {}

    public record Supplier(
            @DefaultValue("60") long account429DefaultCooldownSeconds,
            @DefaultValue("3") int accountUnhealthyThreshold,
            @DefaultValue("30") long accountProbeIntervalSeconds,
            @DefaultValue("7") int balanceChangelogRetentionDays,
            @DefaultValue("topic_supplier_ledger") String ledgerTopic,
            @DefaultValue("tag_settle") String ledgerTag,
            @DefaultValue("pg_supplier_ledger") String ledgerProducerGroup,
            @DefaultValue("cg_supplier_supplier_ledger_settle") String ledgerConsumerGroup
    ) {}

    public record Events(
            @DefaultValue("30") long republishIntervalSeconds,
            @DefaultValue("30") long republishOlderThanSeconds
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
