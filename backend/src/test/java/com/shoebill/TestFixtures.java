package com.shoebill;

import com.shoebill.common.config.ShoebillProperties;
import java.math.BigDecimal;

public final class TestFixtures {

    public static final String ACTIVE_API_KEY = "sb-sk-test-active-key-0001";
    public static final String DISABLED_USER_API_KEY = "sb-sk-test-disabled-user-0002";
    public static final String UNLIMITED_USER_API_KEY = "sb-sk-test-unlimited-user-0003";
    public static final String INTERNAL_TOKEN = "test-internal-secret-token";

    private TestFixtures() {
    }

    public static ShoebillProperties properties(String adminToken, String internalToken, long queueHeartbeatSec) {
        return new ShoebillProperties(
                new ShoebillProperties.Instance("gw-test-1", "http://127.0.0.1:8080"),
                new ShoebillProperties.Security(adminToken, internalToken,
                        "ZGV2LW9ubHktMzItYnl0ZS1rZXktY2hhbmdlLW1lISE="),
                new ShoebillProperties.Redis(
                        "redis://127.0.0.1:6379", "", 0,
                        500L, 500L, 0, 90_000L, 15_000L, 30_000L, 550L
                ),
                new ShoebillProperties.Pubsub(
                        "shoebill:pubsub:config_reload", "shoebill:pubsub:lite_active", 30L
                ),
                new ShoebillProperties.Ratelimiter(
                        new BigDecimal("500"), 600L, 60L, 100L, 600L, 10L, 10_000L,
                        queueHeartbeatSec, 120_000L, 2_000L,
                        new BigDecimal("0.80"), new BigDecimal("0.50"), 60_000L,
                        new BigDecimal("0.10"), 100_000, new BigDecimal("3.2")
                ),
                new ShoebillProperties.Routing(3, 300L),
                new ShoebillProperties.Supplier(
                        60L, 3, 30L, 7,
                        "topic_supplier_ledger", "tag_settle",
                        "pg_supplier_ledger", "cg_supplier_supplier_ledger_settle"
                ),
                new ShoebillProperties.Events(30L, 30L),
                new ShoebillProperties.Upstream(5_000L, 8, 8),
                new ShoebillProperties.Scheduler(16, 16, 4),
                new ShoebillProperties.RecordWriter(10_000, 50, 5L),
                new ShoebillProperties.Rocketmq(
                        "127.0.0.1:8081", "", "", false,
                        "topic_ratelimit_wait", "tag_enqueue", "pg_ratelimit_wait",
                        "cg_ratelimiter_ratelimit_wait_enqueue",
                        "topic_user_quota", "tag_sync", "pg_user_quota",
                        "cg_consumption_user_quota_sync", true, 60L,
                        "topic_ratelimit_verify", "cg_verify_ratelimit_verify_enqueue"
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

    public static ShoebillProperties defaultProperties() {
        return properties("", INTERNAL_TOKEN, 1L);
    }
}
