package com.shoebill.common.config;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.stereotype.Component;

/**
 * {@link ShoebillProperties} 启动期强校验器：在所有单例 Bean 实例化完成后触发校验。
 * 聚合各项配置错误后一次性抛出 {@link IllegalStateException} 阻止服务带病启动，重点约束：
 * 内部令牌非空、凭证加密密钥必须为解码后 32 字节的合法 Base64、Redis 超时固定 500ms 且
 * 不重试、租约 TTL 与心跳周期匹配、核心 Pub/Sub 频道及 RocketMQ Topic/Tag/Group 名称固定，
 * 以及限流系数、线程池和队列容量的边界范围。
 */
@Component
public class ShoebillPropertiesValidator implements SmartInitializingSingleton {

    private final ShoebillProperties properties;

    public ShoebillPropertiesValidator(ShoebillProperties properties) {
        this.properties = properties;
    }

    @Override
    public void afterSingletonsInstantiated() {
        validate(properties);
    }

    public void validate(ShoebillProperties props) {
        List<String> errors = new ArrayList<>();
        if (props == null) {
            throw new IllegalStateException("shoebill configuration must not be null");
        }

        if (props.instance() == null || isBlank(props.instance().id())) {
            errors.add("shoebill.instance.id must not be blank");
        }
        if (props.security() == null || isBlank(props.security().internalToken())) {
            errors.add("shoebill.security.internal-token must not be blank");
        } else if (isBlank(props.security().credentialEncryptionKey())) {
            errors.add("shoebill.security.credential-encryption-key must not be blank");
        } else {
            try {
                byte[] decoded = Base64.getDecoder().decode(props.security().credentialEncryptionKey().trim());
                if (decoded.length != 32) {
                    errors.add("shoebill.security.credential-encryption-key must decode to exactly 32 bytes");
                }
            } catch (IllegalArgumentException ex) {
                errors.add("shoebill.security.credential-encryption-key must be valid Base64");
            }
        }

        validateRedis(props.redis(), errors);
        validatePubsub(props.pubsub(), errors);
        validateRatelimiter(props.ratelimiter(), errors);
        validateRoutingAndSupplier(props.routing(), props.supplier(), props.events(), errors);
        validatePools(props.upstream(), props.scheduler(), props.recordWriter(), errors);
        validateRocketmq(props.rocketmq(), errors);
        validateOauth(props.oauth(), errors);

        if (!errors.isEmpty()) {
            throw new IllegalStateException("Invalid shoebill configuration: " + String.join("; ", errors));
        }
    }

    private void validateRedis(ShoebillProperties.Redis r, List<String> errors) {
        if (r == null) {
            errors.add("shoebill.redis must not be null");
            return;
        }
        if (isBlank(r.address())) {
            errors.add("shoebill.redis.address must not be blank");
        }
        if (r.database() < 0) {
            errors.add("shoebill.redis.database must be >= 0");
        }
        if (r.timeout() != 500L) {
            errors.add("shoebill.redis.timeout must be fixed at 500ms");
        }
        if (r.connectTimeout() != 500L) {
            errors.add("shoebill.redis.connect-timeout must be fixed at 500ms");
        }
        if (r.retryAttempts() != 0) {
            errors.add("shoebill.redis.retry-attempts must be fixed at 0");
        }
        if (r.leaseTtlMs() < 30_000L) {
            errors.add("shoebill.redis.lease-ttl-ms must be >= 30000");
        }
        if (r.handoffLeaseMs() < 1_000L) {
            errors.add("shoebill.redis.handoff-lease-ms must be >= 1000");
        }
        if (r.heartbeatIntervalMs() < 1_000L || r.heartbeatIntervalMs() >= r.leaseTtlMs()) {
            errors.add("shoebill.redis.heartbeat-interval-ms must be >= 1000 and < lease-ttl-ms");
        }
        if (r.commandTimeoutGuardMs() < 500L) {
            errors.add("shoebill.redis.command-timeout-guard-ms must be >= 500");
        }
    }

    private void validatePubsub(ShoebillProperties.Pubsub p, List<String> errors) {
        if (p == null) {
            errors.add("shoebill.pubsub must not be null");
            return;
        }
        if (!"shoebill:pubsub:config_reload".equals(p.configReloadChannel())) {
            errors.add("shoebill.pubsub.config-reload-channel must be shoebill:pubsub:config_reload");
        }
        if (!"shoebill:pubsub:lite_active".equals(p.liteActiveChannel())) {
            errors.add("shoebill.pubsub.lite-active-channel must be shoebill:pubsub:lite_active");
        }
        if (p.fingerprintFallbackSeconds() < 5L) {
            errors.add("shoebill.pubsub.fingerprint-fallback-seconds must be >= 5");
        }
    }

    private void validateRatelimiter(ShoebillProperties.Ratelimiter rl, List<String> errors) {
        if (rl == null) {
            errors.add("shoebill.ratelimiter must not be null");
            return;
        }
        if (rl.defaultServiceQps() == null || rl.defaultServiceQps().compareTo(BigDecimal.ONE) < 0) {
            errors.add("shoebill.ratelimiter.default-service-qps must be >= 1");
        }
        if (rl.defaultMaxExecSeconds() < 1L) {
            errors.add("shoebill.ratelimiter.default-max-exec-seconds must be >= 1");
        }
        if (rl.defaultMaxWaitSeconds() < 1L || rl.defaultMaxWaitSeconds() > 600L) {
            errors.add("shoebill.ratelimiter.default-max-wait-seconds must be in [1, 600]");
        }
        if (rl.defaultUserQueueLimit() < 1L || rl.nonCancellableHardCapSeconds() < 1L) {
            errors.add("defaultUserQueueLimit and nonCancellableHardCapSeconds must be >= 1");
        }
        if (rl.starvationProtectSeconds() < 1L || rl.starvationThresholdMs() < 1_000L) {
            errors.add("starvationProtectSeconds must be >= 1 and starvationThresholdMs >= 1000");
        }
        if (rl.queueHeartbeatIntervalSeconds() < 1L || rl.gcraRecoverUnusedTtlMs() < 1_000L) {
            errors.add("queueHeartbeatIntervalSeconds >= 1 and gcraRecoverUnusedTtlMs >= 1000");
        }
        BigDecimal minZeroOne = new BigDecimal("0.10");
        if (rl.upstream429Factor() == null
                || rl.upstream429Factor().compareTo(minZeroOne) < 0
                || rl.upstream429Factor().compareTo(BigDecimal.ONE) > 0) {
            errors.add("shoebill.ratelimiter.upstream-429-factor must be in [0.10, 1.00]");
        }
        if (rl.upstream429MinFactor() == null
                || rl.upstream429MinFactor().compareTo(minZeroOne) < 0
                || rl.upstream429MinFactor().compareTo(BigDecimal.ONE) > 0) {
            errors.add("shoebill.ratelimiter.upstream-429-min-factor must be in [0.10, 1.00]");
        }
        if (rl.upstream429MinFactor() != null && rl.upstream429Factor() != null
                && rl.upstream429MinFactor().compareTo(rl.upstream429Factor()) > 0) {
            errors.add("upstream-429-min-factor must be <= upstream-429-factor");
        }
        if (rl.upstream429RecoverStep() == null
                || rl.upstream429RecoverStep().compareTo(new BigDecimal("0.01")) < 0
                || rl.upstream429RecoverStep().compareTo(BigDecimal.ONE) > 0) {
            errors.add("shoebill.ratelimiter.upstream-429-recover-step must be in [0.01, 1.00]");
        }
        if (rl.tokenizerMaxExactChars() < 1_000) {
            errors.add("shoebill.ratelimiter.tokenizer-max-exact-chars must be >= 1000");
        }
        if (rl.tokenEstimateByteDivisor() == null
                || rl.tokenEstimateByteDivisor().compareTo(BigDecimal.ONE) <= 0) {
            errors.add("shoebill.ratelimiter.token-estimate-byte-divisor must be > 1");
        }
    }

    private void validateRoutingAndSupplier(
            ShoebillProperties.Routing routing,
            ShoebillProperties.Supplier supplier,
            ShoebillProperties.Events events,
            List<String> errors
    ) {
        if (routing != null) {
            if (routing.maxAttempts() < 1 || routing.maxAttempts() > 10) {
                errors.add("shoebill.routing.max-attempts must be in [1, 10]");
            }
            if (routing.affinityTtlSeconds() < 1L) {
                errors.add("shoebill.routing.affinity-ttl-seconds must be >= 1");
            }
        }
        if (supplier != null) {
            if (supplier.account429DefaultCooldownSeconds() < 1L) {
                errors.add("shoebill.supplier.account-429-default-cooldown-seconds must be >= 1");
            }
            if (supplier.accountUnhealthyThreshold() < 1) {
                errors.add("shoebill.supplier.account-unhealthy-threshold must be >= 1");
            }
            if (supplier.accountProbeIntervalSeconds() < 1L) {
                errors.add("shoebill.supplier.account-probe-interval-seconds must be >= 1");
            }
            if (supplier.balanceChangelogRetentionDays() < 1) {
                errors.add("shoebill.supplier.balance-changelog-retention-days must be >= 1");
            }
            if (!"topic_supplier_ledger".equals(supplier.ledgerTopic())) {
                errors.add("shoebill.supplier.ledger-topic must be topic_supplier_ledger");
            }
            if (!"tag_settle".equals(supplier.ledgerTag())) {
                errors.add("shoebill.supplier.ledger-tag must be tag_settle");
            }
            if (!"pg_supplier_ledger".equals(supplier.ledgerProducerGroup())) {
                errors.add("shoebill.supplier.ledger-producer-group must be pg_supplier_ledger");
            }
            if (!"cg_supplier_supplier_ledger_settle".equals(supplier.ledgerConsumerGroup())) {
                errors.add("shoebill.supplier.ledger-consumer-group must be cg_supplier_supplier_ledger_settle");
            }
        }
        if (events != null) {
            if (events.republishIntervalSeconds() < 1L || events.republishOlderThanSeconds() < 1L) {
                errors.add("shoebill.events republish intervals must be >= 1");
            }
        }
    }

    private void validatePools(
            ShoebillProperties.Upstream u,
            ShoebillProperties.Scheduler s,
            ShoebillProperties.RecordWriter rw,
            List<String> errors
    ) {
        if (u == null || u.connectTimeoutMs() < 1_000L || u.ioExecutorThreads() < 4 || u.streamWriterThreads() < 4) {
            errors.add("shoebill.upstream pool/timeout settings invalid");
        }
        if (s == null || s.admissionPoolSize() < 4 || s.callbackPoolSize() < 4 || s.heartbeatPoolSize() < 2) {
            errors.add("shoebill.scheduler pool sizes invalid");
        }
        if (rw == null || rw.queueCapacity() < 1_000 || rw.batchSize() < 1 || rw.gracefulShutdownSeconds() < 1L) {
            errors.add("shoebill.record-writer settings invalid");
        }
    }

    private void validateRocketmq(ShoebillProperties.Rocketmq mq, List<String> errors) {
        if (mq == null) {
            errors.add("shoebill.rocketmq must not be null");
            return;
        }
        if (isBlank(mq.endpoints())) {
            errors.add("shoebill.rocketmq.endpoints must not be blank");
        }
        if (!"topic_ratelimit_wait".equals(mq.waitTopic())) {
            errors.add("shoebill.rocketmq.wait-topic must be topic_ratelimit_wait");
        }
        if (!"tag_enqueue".equals(mq.waitTag())) {
            errors.add("shoebill.rocketmq.wait-tag must be tag_enqueue");
        }
        if (!"pg_ratelimit_wait".equals(mq.waitProducerGroup())) {
            errors.add("shoebill.rocketmq.wait-producer-group must be pg_ratelimit_wait");
        }
        if (!"cg_ratelimiter_ratelimit_wait_enqueue".equals(mq.waitConsumerGroup())) {
            errors.add("shoebill.rocketmq.wait-consumer-group must be cg_ratelimiter_ratelimit_wait_enqueue");
        }
        if (!"topic_user_quota".equals(mq.quotaTopic())) {
            errors.add("shoebill.rocketmq.quota-topic must be topic_user_quota");
        }
        if (!"tag_sync".equals(mq.quotaTag())) {
            errors.add("shoebill.rocketmq.quota-tag must be tag_sync");
        }
        if (!"pg_user_quota".equals(mq.quotaProducerGroup())) {
            errors.add("shoebill.rocketmq.quota-producer-group must be pg_user_quota");
        }
        if (!"cg_consumption_user_quota_sync".equals(mq.quotaConsumerGroup())) {
            errors.add("shoebill.rocketmq.quota-consumer-group must be cg_consumption_user_quota_sync");
        }
        if (mq.idleUnsubscribeSeconds() < 10L) {
            errors.add("shoebill.rocketmq.idle-unsubscribe-seconds must be >= 10");
        }
    }

    private void validateOauth(ShoebillProperties.Oauth oauth, List<String> errors) {
        if (oauth == null) {
            return;
        }
        if (oauth.refreshLeadSeconds() < 1L || oauth.refreshSafetySeconds() < 0L || oauth.minUsableSeconds() < 1L) {
            errors.add("shoebill.oauth refresh threshold seconds invalid");
        }
        if (oauth.dedupExtraTtlSeconds() < 1L || oauth.maxRetryCount() < 0 || oauth.retryBackoffSeconds() < 1L) {
            errors.add("shoebill.oauth retry/dedup settings invalid");
        }
        if (!"topic_credential_refresh".equals(oauth.refreshTopic())) {
            errors.add("shoebill.oauth.refresh-topic must be topic_credential_refresh");
        }
        if (!"tag_refresh".equals(oauth.refreshTag())) {
            errors.add("shoebill.oauth.refresh-tag must be tag_refresh");
        }
        if (!"pg_credential_refresh".equals(oauth.refreshProducerGroup())) {
            errors.add("shoebill.oauth.refresh-producer-group must be pg_credential_refresh");
        }
        if (!"cg_supplier_credential_refresh_refresh".equals(oauth.refreshConsumerGroup())) {
            errors.add("shoebill.oauth.refresh-consumer-group must be cg_supplier_credential_refresh_refresh");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
