package com.shoebill;

import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.proxy.ChatAdmissionService;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.KeyIdentity;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.UserIdentity;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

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
                new ShoebillProperties.Security(adminToken, internalToken),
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
                new ShoebillProperties.Upstream(5_000L, 8, 8),
                new ShoebillProperties.Scheduler(16, 16, 4),
                new ShoebillProperties.RecordWriter(10_000, 50, 5L),
                new ShoebillProperties.Rocketmq(
                        "127.0.0.1:8081", "", "", false,
                        "topic_ratelimit_wait", "tag_enqueue", "pg_ratelimit_wait",
                        "cg_ratelimiter_ratelimit_wait_enqueue",
                        "topic_user_quota", "tag_sync", "pg_user_quota",
                        "cg_gateway_user_quota_sync", true, 60L,
                        "topic_ratelimit_verify", "cg_verify_ratelimit_verify_enqueue"
                ),
                new ShoebillProperties.Grafana("", "")
        );
    }

    public static ShoebillProperties defaultProperties() {
        return properties("", INTERNAL_TOKEN, 1L);
    }

    public static GatewayConfigSnapshot snapshotWithUpstream(
            String baseUrl,
            boolean supportsCancel,
            long maxExecSeconds,
            long maxWaitSeconds,
            long nonCancellableHardCapSeconds,
            List<String> upstreamKeys
    ) {
        GroupPolicy groupA = new GroupPolicy(1L, "group-a", true, 100L);
        GroupPolicy groupB = new GroupPolicy(2L, "group-b", false, 50L);

        LocalDateTime winStart = LocalDateTime.of(2026, 12, 30, 0, 0, 0);
        UserIdentity activeUser = new UserIdentity(
                101L, "alice", 1L, "group-a", "active",
                new BigDecimal("1.000000"), "5h", winStart, new BigDecimal("0.000000")
        );
        UserIdentity disabledUser = new UserIdentity(
                102L, "bob-disabled", 1L, "group-a", "disabled",
                new BigDecimal("1.000000"), "5h", winStart, new BigDecimal("0.000000")
        );
        UserIdentity unlimitedUser = new UserIdentity(
                103L, "charlie-unlimited", 1L, "group-a", "active",
                null, "1w", winStart, new BigDecimal("0.000000")
        );

        KeyIdentity activeKey = new KeyIdentity(
                201L, 101L, 1L, "sb-sk-test...0001", "active", "active"
        );
        KeyIdentity disabledUserKey = new KeyIdentity(
                202L, 102L, 1L, "sb-sk-test...0002", "active", "disabled"
        );
        KeyIdentity unlimitedUserKey = new KeyIdentity(
                203L, 103L, 1L, "sb-sk-test...0003", "active", "active"
        );

        ModelPolicy activeModel = new ModelPolicy(
                10L, "gpt-4.1", 100L, "mock-provider", baseUrl, supportsCancel,
                "upstream-gpt-4.1", 20L, 600L, 100_000L, 256L, maxExecSeconds,
                5L, maxWaitSeconds,
                new BigDecimal("3.000000"), new BigDecimal("0.300000"), new BigDecimal("15.000000"),
                "active", upstreamKeys
        );
        ModelPolicy disabledModel = new ModelPolicy(
                11L, "disabled-model", 100L, "mock-provider", baseUrl, true,
                "upstream-disabled", 10L, null, null, 256L, 60L,
                5L, 60L,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                "disabled", upstreamKeys
        );
        ModelPolicy forbiddenModel = new ModelPolicy(
                12L, "group-b-only-model", 100L, "mock-provider", baseUrl, true,
                "upstream-group-b", 10L, null, null, 256L, 60L,
                5L, 60L,
                BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                "active", upstreamKeys
        );

        GroupModelPolicy gmA = new GroupModelPolicy(
                1001L, 1L, "group-a", 10L, "gpt-4.1",
                new BigDecimal("70"), 5L, 10L, 14L, 420L, 70_000L
        );
        GroupModelPolicy gmBOnly = new GroupModelPolicy(
                1002L, 2L, "group-b", 12L, "group-b-only-model",
                new BigDecimal("100"), 5L, 10L, 10L, 0L, 0L
        );

        return new GatewayConfigSnapshot(
                Map.of(
                        ChatAdmissionService.sha256Hex(ACTIVE_API_KEY), activeKey,
                        ChatAdmissionService.sha256Hex(DISABLED_USER_API_KEY), disabledUserKey,
                        ChatAdmissionService.sha256Hex(UNLIMITED_USER_API_KEY), unlimitedUserKey
                ),
                Map.of(
                        101L, activeUser,
                        102L, disabledUser,
                        103L, unlimitedUser
                ),
                Map.of(
                        1L, groupA,
                        2L, groupB
                ),
                Map.of(
                        "gpt-4.1", activeModel,
                        "disabled-model", disabledModel,
                        "group-b-only-model", forbiddenModel
                ),
                Map.of(
                        10L, activeModel,
                        11L, disabledModel,
                        12L, forbiddenModel
                ),
                Map.of(
                        "1:10", gmA,
                        "2:12", gmBOnly
                ),
                List.of(gmA, gmBOnly),
                Map.of("service_qps_limit", "500"),
                new BigDecimal("500"),
                "",
                maxExecSeconds,
                maxWaitSeconds,
                100L,
                nonCancellableHardCapSeconds,
                10L,
                "test-fp-v1",
                1L
        );
    }
}
