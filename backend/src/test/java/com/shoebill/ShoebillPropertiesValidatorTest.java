package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.config.ShoebillPropertiesValidator;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class ShoebillPropertiesValidatorTest {

    private final ShoebillPropertiesValidator validator = new ShoebillPropertiesValidator(null);

    private static ShoebillProperties baseProperties() {
        return new ShoebillProperties(
                new ShoebillProperties.Instance("gw-local-1", ""),
                new ShoebillProperties.Security("", "change-me-internal",
                        "ZGV2LW9ubHktMzItYnl0ZS1rZXktY2hhbmdlLW1lISE="),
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
                new ShoebillProperties.Routing(3, 300L),
                new ShoebillProperties.Supplier(
                        60L, 3, 30L, 7,
                        "topic_supplier_ledger", "tag_settle",
                        "pg_supplier_ledger", "cg_supplier_supplier_ledger_settle"
                ),
                new ShoebillProperties.Events(30L, 30L),
                new ShoebillProperties.Upstream(15000L, 32, 32),
                new ShoebillProperties.Scheduler(64, 64, 4),
                new ShoebillProperties.RecordWriter(50000, 50, 15L),
                new ShoebillProperties.Rocketmq(
                        "127.0.0.1:8081", "", "", false,
                        "topic_ratelimit_wait", "tag_enqueue",
                        "pg_ratelimit_wait", "cg_ratelimiter_ratelimit_wait_enqueue",
                        "topic_user_quota", "tag_sync",
                        "pg_user_quota", "cg_consumption_user_quota_sync",
                        true, 60L, "topic_ratelimit_verify", "cg_verify_ratelimit_verify_enqueue"
                ),
                new ShoebillProperties.Oauth(
                        new ShoebillProperties.Oauth.Chatgpt(
                                "https://auth.openai.com/oauth/authorize",
                                "https://auth.openai.com/oauth/token",
                                "app_EMoamEEZ73f0CkXaXp7hrann",
                                "http://localhost:1455/auth/callback",
                                "openid profile email offline_access"
                        ),
                        1800L, 600L, 120L, "0,10,30,60,120,300,600,1200,1800", 300L, 3, 30L,
                        "topic_credential_refresh", "tag_refresh",
                        "pg_credential_refresh", "cg_supplier_credential_refresh_refresh"
                ),
                new ShoebillProperties.Grafana("", "")
        );
    }

    private static ShoebillProperties withRedis(ShoebillProperties.Redis redis) {
        ShoebillProperties p = baseProperties();
        return new ShoebillProperties(
                p.instance(), p.security(), redis, p.pubsub(), p.ratelimiter(),
                p.routing(), p.supplier(), p.events(),
                p.upstream(), p.scheduler(), p.recordWriter(), p.rocketmq(), p.oauth(), p.grafana()
        );
    }

    private static ShoebillProperties withRatelimiter(ShoebillProperties.Ratelimiter rl) {
        ShoebillProperties p = baseProperties();
        return new ShoebillProperties(
                p.instance(), p.security(), p.redis(), p.pubsub(), rl,
                p.routing(), p.supplier(), p.events(),
                p.upstream(), p.scheduler(), p.recordWriter(), p.rocketmq(), p.oauth(), p.grafana()
        );
    }

    private static ShoebillProperties withRocketmq(ShoebillProperties.Rocketmq mq) {
        ShoebillProperties p = baseProperties();
        return new ShoebillProperties(
                p.instance(), p.security(), p.redis(), p.pubsub(), p.ratelimiter(),
                p.routing(), p.supplier(), p.events(),
                p.upstream(), p.scheduler(), p.recordWriter(), mq, p.oauth(), p.grafana()
        );
    }

    private static ShoebillProperties withSupplier(ShoebillProperties.Supplier supplier) {
        ShoebillProperties p = baseProperties();
        return new ShoebillProperties(
                p.instance(), p.security(), p.redis(), p.pubsub(), p.ratelimiter(),
                p.routing(), supplier, p.events(),
                p.upstream(), p.scheduler(), p.recordWriter(), p.rocketmq(), p.oauth(), p.grafana()
        );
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
        ShoebillProperties.Redis r = baseProperties().redis();
        assertThrows(IllegalStateException.class, () -> validator.validate(withRedis(
                new ShoebillProperties.Redis(r.address(), r.password(), r.database(),
                        1000L, r.connectTimeout(), r.retryAttempts(), r.leaseTtlMs(),
                        r.handoffLeaseMs(), r.heartbeatIntervalMs(), r.commandTimeoutGuardMs())
        )));
    }

    @Test
    void rocketmqAndSupplierNamingRulesAreEnforced() {
        ShoebillProperties.Rocketmq mq = baseProperties().rocketmq();
        assertThrows(IllegalStateException.class, () -> validator.validate(withRocketmq(
                new ShoebillProperties.Rocketmq(
                        mq.endpoints(), mq.accessKey(), mq.secretKey(), mq.enableSsl(),
                        mq.waitTopic(), mq.waitTag(), mq.waitProducerGroup(), mq.waitConsumerGroup(),
                        mq.quotaTopic(), mq.quotaTag(), mq.quotaProducerGroup(), "cg_wrong_group",
                        mq.liteSelective(), mq.idleUnsubscribeSeconds(), mq.verifyTopic(), mq.verifyConsumerGroup()
                )
        )));

        ShoebillProperties.Supplier sp = baseProperties().supplier();
        assertThrows(IllegalStateException.class, () -> validator.validate(withSupplier(
                new ShoebillProperties.Supplier(
                        sp.account429DefaultCooldownSeconds(), sp.accountUnhealthyThreshold(),
                        sp.accountProbeIntervalSeconds(), sp.balanceChangelogRetentionDays(),
                        "wrong_topic", sp.ledgerTag(), sp.ledgerProducerGroup(), sp.ledgerConsumerGroup()
                )
        )));
    }

    @Test
    void upstream429MinFactorGreaterThanFactorThrows() {
        ShoebillProperties.Ratelimiter rl = baseProperties().ratelimiter();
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
}
