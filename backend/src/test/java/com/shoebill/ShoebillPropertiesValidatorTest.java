package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.config.ShoebillPropertiesValidator;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ShoebillPropertiesValidatorTest {

    private final ShoebillPropertiesValidator validator = new ShoebillPropertiesValidator(null);

    private static ShoebillProperties baseProperties() {
        return new ShoebillProperties(
                new ShoebillProperties.Instance("gw-local-1", ""),
                new ShoebillProperties.Security("", "change-me-internal"),
                new ShoebillProperties.Redis(
                        "redis://127.0.0.1:6379", "", 0,
                        500L, 500L, 0, 90000L, 15000L, 30000L, 550L
                ),
                new ShoebillProperties.Pubsub(
                        "shoebill:pubsub:config_reload", "shoebill:pubsub:lite_active", 30L
                ),
                new ShoebillProperties.Ratelimiter(
                        new BigDecimal("500"), 600L, 60L, 100L, 600L, 10L, 10000L,
                        5L, 120000L, 2000L,
                        new BigDecimal("0.80"), new BigDecimal("0.50"), 60000L,
                        new BigDecimal("0.10"), 100000, new BigDecimal("3.2")
                ),
                new ShoebillProperties.Upstream(15000L, 32, 32),
                new ShoebillProperties.Scheduler(64, 64, 4),
                new ShoebillProperties.RecordWriter(50000, 50, 15L),
                new ShoebillProperties.Rocketmq(
                        "127.0.0.1:8081", "", "", false,
                        "topic_ratelimit_wait", "tag_enqueue",
                        "pg_ratelimit_wait", "cg_ratelimiter_ratelimit_wait_enqueue",
                        "topic_user_quota", "tag_sync",
                        "pg_user_quota", "cg_gateway_user_quota_sync",
                        true, 60L, "topic_ratelimit_verify", "cg_verify_ratelimit_verify_enqueue"
                ),
                new ShoebillProperties.Grafana("", "")
        );
    }

    private static ShoebillProperties withRedis(ShoebillProperties.Redis redis) {
        ShoebillProperties p = baseProperties();
        return new ShoebillProperties(
                p.instance(), p.security(), redis, p.pubsub(), p.ratelimiter(),
                p.upstream(), p.scheduler(), p.recordWriter(), p.rocketmq(), p.grafana()
        );
    }

    private static ShoebillProperties withRatelimiter(ShoebillProperties.Ratelimiter rl) {
        ShoebillProperties p = baseProperties();
        return new ShoebillProperties(
                p.instance(), p.security(), p.redis(), p.pubsub(), rl,
                p.upstream(), p.scheduler(), p.recordWriter(), p.rocketmq(), p.grafana()
        );
    }

    private static ShoebillProperties withRocketmq(ShoebillProperties.Rocketmq mq) {
        ShoebillProperties p = baseProperties();
        return new ShoebillProperties(
                p.instance(), p.security(), p.redis(), p.pubsub(), p.ratelimiter(),
                p.upstream(), p.scheduler(), p.recordWriter(), mq, p.grafana()
        );
    }

    private static ShoebillProperties.Ratelimiter baseRatelimiter() {
        return baseProperties().ratelimiter();
    }

    private static ShoebillProperties.Redis baseRedis() {
        return baseProperties().redis();
    }

    private static ShoebillProperties.Rocketmq baseRocketmq() {
        return baseProperties().rocketmq();
    }

    @Test
    void validApplicationPropertiesConfigurationPasses() {
        assertDoesNotThrow(() -> validator.validate(baseProperties()));
    }

    @Test
    void nullPropertiesThrows() {
        assertThrows(IllegalStateException.class, () -> validator.validate(null));
    }

    @Test
    void redisTimeoutNot500Throws() {
        ShoebillProperties.Redis r = baseRedis();
        assertThrows(IllegalStateException.class, () -> validator.validate(withRedis(
                new ShoebillProperties.Redis(r.address(), r.password(), r.database(),
                        1000L, r.connectTimeout(), r.retryAttempts(), r.leaseTtlMs(),
                        r.handoffLeaseMs(), r.heartbeatIntervalMs(), r.commandTimeoutGuardMs())
        )));
    }

    @Test
    void redisRetryAttemptsNotZeroThrows() {
        ShoebillProperties.Redis r = baseRedis();
        assertThrows(IllegalStateException.class, () -> validator.validate(withRedis(
                new ShoebillProperties.Redis(r.address(), r.password(), r.database(),
                        r.timeout(), r.connectTimeout(), 1, r.leaseTtlMs(),
                        r.handoffLeaseMs(), r.heartbeatIntervalMs(), r.commandTimeoutGuardMs())
        )));
    }

    @Test
    void redisHeartbeatIntervalGreaterOrEqualLeaseTtlThrows() {
        ShoebillProperties.Redis r = baseRedis();
        assertThrows(IllegalStateException.class, () -> validator.validate(withRedis(
                new ShoebillProperties.Redis(r.address(), r.password(), r.database(),
                        r.timeout(), r.connectTimeout(), r.retryAttempts(), r.leaseTtlMs(),
                        r.handoffLeaseMs(), r.leaseTtlMs(), r.commandTimeoutGuardMs())
        )));
        assertThrows(IllegalStateException.class, () -> validator.validate(withRedis(
                new ShoebillProperties.Redis(r.address(), r.password(), r.database(),
                        r.timeout(), r.connectTimeout(), r.retryAttempts(), r.leaseTtlMs(),
                        r.handoffLeaseMs(), r.leaseTtlMs() + 1000L, r.commandTimeoutGuardMs())
        )));
    }

    @Test
    void rocketmqInvalidWaitTopicThrows() {
        ShoebillProperties.Rocketmq mq = baseRocketmq();
        assertThrows(IllegalStateException.class, () -> validator.validate(withRocketmq(
                new ShoebillProperties.Rocketmq(
                        mq.endpoints(), mq.accessKey(), mq.secretKey(), mq.enableSsl(),
                        "topic_wrong_wait", mq.waitTag(), mq.waitProducerGroup(), mq.waitConsumerGroup(),
                        mq.quotaTopic(), mq.quotaTag(), mq.quotaProducerGroup(), mq.quotaConsumerGroup(),
                        mq.liteSelective(), mq.idleUnsubscribeSeconds(), mq.verifyTopic(), mq.verifyConsumerGroup()
                )
        )));
    }

    @Test
    void rocketmqInvalidQuotaConsumerGroupThrows() {
        ShoebillProperties.Rocketmq mq = baseRocketmq();
        assertThrows(IllegalStateException.class, () -> validator.validate(withRocketmq(
                new ShoebillProperties.Rocketmq(
                        mq.endpoints(), mq.accessKey(), mq.secretKey(), mq.enableSsl(),
                        mq.waitTopic(), mq.waitTag(), mq.waitProducerGroup(), mq.waitConsumerGroup(),
                        mq.quotaTopic(), mq.quotaTag(), mq.quotaProducerGroup(), "cg_wrong_group",
                        mq.liteSelective(), mq.idleUnsubscribeSeconds(), mq.verifyTopic(), mq.verifyConsumerGroup()
                )
        )));
    }

    @Test
    void upstream429MinFactorGreaterThanFactorThrows() {
        ShoebillProperties.Ratelimiter rl = baseRatelimiter();
        assertThrows(IllegalStateException.class, () -> validator.validate(withRatelimiter(
                new ShoebillProperties.Ratelimiter(
                        rl.defaultServiceQps(), rl.defaultMaxExecSeconds(), rl.defaultMaxWaitSeconds(),
                        rl.defaultUserQueueLimit(), rl.nonCancellableHardCapSeconds(),
                        rl.starvationProtectSeconds(), rl.starvationThresholdMs(),
                        rl.queueHeartbeatIntervalSeconds(), rl.gcraRecoverUnusedTtlMs(),
                        rl.upstream429CooldownMs(),
                        new BigDecimal("0.60"), new BigDecimal("0.80"),
                        rl.upstream429RecoverAfterMs(), rl.upstream429RecoverStep(),
                        rl.tokenizerMaxExactChars(), rl.tokenEstimateByteDivisor()
                )
        )));
    }

    @Test
    void defaultServiceQpsLessThanOneThrows() {
        ShoebillProperties.Ratelimiter rl = baseRatelimiter();
        assertThrows(IllegalStateException.class, () -> validator.validate(withRatelimiter(
                new ShoebillProperties.Ratelimiter(
                        new BigDecimal("0.5"), rl.defaultMaxExecSeconds(), rl.defaultMaxWaitSeconds(),
                        rl.defaultUserQueueLimit(), rl.nonCancellableHardCapSeconds(),
                        rl.starvationProtectSeconds(), rl.starvationThresholdMs(),
                        rl.queueHeartbeatIntervalSeconds(), rl.gcraRecoverUnusedTtlMs(),
                        rl.upstream429CooldownMs(),
                        rl.upstream429Factor(), rl.upstream429MinFactor(),
                        rl.upstream429RecoverAfterMs(), rl.upstream429RecoverStep(),
                        rl.tokenizerMaxExactChars(), rl.tokenEstimateByteDivisor()
                )
        )));
    }
}
