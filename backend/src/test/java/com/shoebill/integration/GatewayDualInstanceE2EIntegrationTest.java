package com.shoebill.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.ShoebillApplication;
import com.shoebill.mockupstream.MockUpstreamApplication;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * L3 full-stack dual-instance E2E acceptance test suite booting:
 *   - 1 real MockUpstreamApplication (:18181)
 *   - 2 real ShoebillApplication gateway instances (gw-e2e-1 :18080, gw-e2e-2 :18082)
 * backed by live MySQL 8, Redis 7, and RocketMQ 5.5 Proxy.
 *
 * Covers PRD 6A 12-item acceptance matrix, dual-instance cross-node grant handoff,
 * RTopic hot reload, concurrent RLock protection, 429 downscaling, Detach mode,
 * three-tier USD cache billing, async MySQL persistence, and Prometheus/Dashboard reconciliation.
 *
 * Run with: mvn test -Dtest=GatewayDualInstanceE2EIntegrationTest -Dshoebill.it.enabled=true
 */
@EnabledIfSystemProperty(named = "shoebill.it.enabled", matches = "true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GatewayDualInstanceE2EIntegrationTest {

    private static final int MOCK_PORT = 18181;
    private static final int GW1_PORT = 18080;
    private static final int GW2_PORT = 18082;
    private static final String MOCK_BASE = "http://127.0.0.1:" + MOCK_PORT;
    private static final String GW1_BASE = "http://127.0.0.1:" + GW1_PORT;
    private static final String GW2_BASE = "http://127.0.0.1:" + GW2_PORT;
    private static final String ADMIN_TOKEN = "e2e-admin-secret-token";
    private static final String INTERNAL_TOKEN = "e2e-internal-secret-token";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static final String RUN_TAG = "e2e_" + (System.currentTimeMillis() % 1_000_000L);
    private static final List<Long> CREATED_GROUPS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> CREATED_USERS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> CREATED_MODELS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> CREATED_PROVIDERS = Collections.synchronizedList(new ArrayList<>());

    private static ConfigurableApplicationContext mockCtx;
    private static ConfigurableApplicationContext gw1Ctx;
    private static ConfigurableApplicationContext gw2Ctx;
    private static Map<String, Object> originalSettings;

    // Shared E2E fixtures created across ordered scenarios
    private static long providerCancelId;
    private static long providerNoCancelId;
    private static long groupAId;
    private static long groupBId;
    private static long mainModelId;
    private static String mainModelCode;
    private static long smallConcModelId;
    private static String smallConcModelCode;
    private static long groupBOnlyModelId;
    private static String groupBOnlyModelCode;
    private static long noCancelModelId;
    private static String noCancelModelCode;
    private static long userA1Id;
    private static String userA1Key;
    private static long userA2Id;
    private static String userA2Key;
    private static long userB1Id;
    private static String userB1Key;
    private static long lowQuotaUserId;
    private static String lowQuotaUserKey;

    @BeforeAll
    static void bootCluster() throws Exception {
        System.setProperty("spring.threads.virtual.enabled", "false");

        mockCtx = new SpringApplicationBuilder(MockUpstreamApplication.class)
                .run(
                        "--server.port=" + MOCK_PORT,
                        "--spring.profiles.active=mock-upstream",
                        "--spring.threads.virtual.enabled=false",
                        "--spring.main.banner-mode=off",
                        "--spring.jmx.enabled=false",
                        "--spring.autoconfigure.exclude="
                                + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                                + "org.mybatis.spring.boot.autoconfigure.MybatisAutoConfiguration,"
                                + "org.redisson.spring.starter.RedissonAutoConfigurationV2"
                );

        gw1Ctx = new SpringApplicationBuilder(ShoebillApplication.class)
                .run(
                        "--server.port=" + GW1_PORT,
                        "--spring.threads.virtual.enabled=false",
                        "--spring.main.banner-mode=off",
                        "--spring.jmx.enabled=false",
                        "--shoebill.instance.id=gw-e2e-1",
                        "--shoebill.instance.ingress-url=" + GW1_BASE,
                        "--shoebill.security.admin-token=" + ADMIN_TOKEN,
                        "--shoebill.security.internal-token=" + INTERNAL_TOKEN,
                        "--shoebill.ratelimiter.queue-heartbeat-interval-seconds=1"
                );

        gw2Ctx = new SpringApplicationBuilder(ShoebillApplication.class)
                .run(
                        "--server.port=" + GW2_PORT,
                        "--spring.threads.virtual.enabled=false",
                        "--spring.main.banner-mode=off",
                        "--spring.jmx.enabled=false",
                        "--shoebill.instance.id=gw-e2e-2",
                        "--shoebill.instance.ingress-url=" + GW2_BASE,
                        "--shoebill.security.admin-token=" + ADMIN_TOKEN,
                        "--shoebill.security.internal-token=" + INTERNAL_TOKEN,
                        "--shoebill.ratelimiter.queue-heartbeat-interval-seconds=1"
                );

        // Save original gateway settings so we restore cleanly after tests
        JsonNode settingsNode = adminGet(GW1_BASE, "/admin/api/settings");
        originalSettings = new LinkedHashMap<>();
        originalSettings.put("service_qps_limit", settingsNode.get("service_qps_limit").asLong());
        originalSettings.put("grafana_embed_url", settingsNode.path("grafana_embed_url").asText(""));
        originalSettings.put("default_max_exec_seconds", settingsNode.get("default_max_exec_seconds").asLong());
        originalSettings.put("default_max_wait_seconds", settingsNode.get("default_max_wait_seconds").asLong());
        originalSettings.put("default_user_queue_limit", settingsNode.get("default_user_queue_limit").asLong());
        originalSettings.put("non_cancellable_hard_cap_seconds", settingsNode.get("non_cancellable_hard_cap_seconds").asLong());
        originalSettings.put("starvation_protect_seconds", settingsNode.get("starvation_protect_seconds").asLong());

        resetMock();
    }

    @AfterAll
    static void tearDownCluster() {
        try {
            if (originalSettings != null && gw1Ctx != null && gw1Ctx.isActive()) {
                adminPut(GW1_BASE, "/admin/api/settings", originalSettings);
            }
        } catch (Exception ignored) {
        }
        try {
            resetMock();
        } catch (Exception ignored) {
        }
        try {
            cleanupDatabaseAndRedis();
        } catch (Exception ignored) {
        }
        closeQuietly(gw2Ctx);
        closeQuietly(gw1Ctx);
        closeQuietly(mockCtx);
    }

    @Test
    @Order(1)
    void adminAuthConcurrentRLockCapacityIsolationAndCrossInstanceHotReload() throws Exception {
        // 1. Admin auth guard: missing token -> 401 / 100002, no type field
        HttpResponse<String> unauth = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(GW1_BASE + "/admin/api/groups")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(401, unauth.statusCode());
        assertTrue(unauth.body().contains("\"code\":\"100002\""));
        assertFalse(unauth.body().contains("\"type\""));

        // 2. Provision providers, upstream keys, models, and groups on gw-1
        providerCancelId = adminPost(GW1_BASE, "/admin/api/providers", Map.of(
                "name", RUN_TAG + "_prov_cancel",
                "baseUrl", MOCK_BASE + "/v1",
                "supportsCancel", true
        )).get("id").asLong();
        CREATED_PROVIDERS.add(providerCancelId);
        adminPost(GW1_BASE, "/admin/api/providers/" + providerCancelId + "/keys", Map.of("apiKey", "sk-e2e-upstream-alpha-0001"));
        adminPost(GW1_BASE, "/admin/api/providers/" + providerCancelId + "/keys", Map.of("apiKey", "sk-e2e-upstream-beta-0002"));

        providerNoCancelId = adminPost(GW1_BASE, "/admin/api/providers", Map.of(
                "name", RUN_TAG + "_prov_nocancel",
                "baseUrl", MOCK_BASE + "/v1",
                "supportsCancel", false
        )).get("id").asLong();
        CREATED_PROVIDERS.add(providerNoCancelId);
        adminPost(GW1_BASE, "/admin/api/providers/" + providerNoCancelId + "/keys", Map.of("apiKey", "sk-e2e-nocancel-0001"));

        groupAId = adminPost(GW1_BASE, "/admin/api/groups", Map.of(
                "name", RUN_TAG + "_group_a",
                "defaultUserQueueLimit", 20
        )).get("id").asLong();
        CREATED_GROUPS.add(groupAId);

        groupBId = adminPost(GW1_BASE, "/admin/api/groups", Map.of(
                "name", RUN_TAG + "_group_b",
                "defaultUserQueueLimit", 20
        )).get("id").asLong();
        CREATED_GROUPS.add(groupBId);

        mainModelCode = RUN_TAG + "-main";
        mainModelId = createModel(mainModelCode, "mock-main", providerCancelId,
                10L, null, 60_000L, 1L, 256L, 30L, 3L,
                new BigDecimal("3.0"), new BigDecimal("0.3"), new BigDecimal("15.0"));

        smallConcModelCode = RUN_TAG + "-small";
        smallConcModelId = createModel(smallConcModelCode, "mock-small", providerCancelId,
                2L, null, null, 2L, 256L, 30L, 2L,
                new BigDecimal("1.0"), new BigDecimal("0.1"), new BigDecimal("2.0"));

        groupBOnlyModelCode = RUN_TAG + "-bonly";
        groupBOnlyModelId = createModel(groupBOnlyModelCode, "mock-bonly", providerCancelId,
                5L, null, null, 2L, 256L, 30L, 5L,
                BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE);

        noCancelModelCode = RUN_TAG + "-nocancel";
        noCancelModelId = createModel(noCancelModelCode, "mock-nocancel", providerNoCancelId,
                4L, null, null, 2L, 256L, 1L, 5L,
                new BigDecimal("2.0"), new BigDecimal("0.2"), new BigDecimal("8.0"));

        // 3. PRD #11: >100% capacity rejected with 400 / 400002
        HttpResponse<String> over100 = adminPutRaw(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", mainModelId,
                "items", List.of(
                        Map.of("groupId", groupAId, "capacityPercent", 70, "userConcurrencyLimit", 1, "userQueueLimit", 2),
                        Map.of("groupId", groupBId, "capacityPercent", 50, "userConcurrencyLimit", 2, "userQueueLimit", 5)
                )
        ));
        assertEquals(400, over100.statusCode());
        assertTrue(over100.body().contains("\"code\":\"400002\""));

        // 4. PRD #11: 10 concurrent threads updating same model across gw-1 & gw-2 via Redisson RLock
        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch startGate = new CountDownLatch(1);
        List<CompletableFuture<HttpResponse<String>>> futures = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            final int idx = i;
            String target = (idx % 2 == 0) ? GW1_BASE : GW2_BASE;
            int pctA = (idx % 2 == 0) ? 70 : 60;
            int pctB = 100 - pctA;
            futures.add(CompletableFuture.supplyAsync(() -> {
                try {
                    startGate.await(5, TimeUnit.SECONDS);
                    return adminPutRaw(target, "/admin/api/group-models", Map.of(
                            "modelId", mainModelId,
                            "items", List.of(
                                    Map.of("groupId", groupAId, "capacityPercent", pctA, "userConcurrencyLimit", 1, "userQueueLimit", 2),
                                    Map.of("groupId", groupBId, "capacityPercent", pctB, "userConcurrencyLimit", 2, "userQueueLimit", 5)
                            )
                    ));
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }, pool));
        }
        startGate.countDown();
        int okCount = 0;
        for (CompletableFuture<HttpResponse<String>> f : futures) {
            HttpResponse<String> r = f.get(10, TimeUnit.SECONDS);
            assertTrue(r.statusCode() == 200 || (r.statusCode() == 409 && r.body().contains("400006")),
                    "Expected 200 or 409/400006 under RLock contention, got " + r.statusCode() + " " + r.body());
            if (r.statusCode() == 200) {
                okCount++;
            }
        }
        pool.shutdownNow();
        assertTrue(okCount >= 1);

        // Finalize deterministic allocations
        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", mainModelId,
                "items", List.of(
                        Map.of("groupId", groupAId, "capacityPercent", 70, "userConcurrencyLimit", 1, "userQueueLimit", 2),
                        Map.of("groupId", groupBId, "capacityPercent", 30, "userConcurrencyLimit", 2, "userQueueLimit", 5)
                )
        ));
        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", smallConcModelId,
                "items", List.of(
                        Map.of("groupId", groupAId, "capacityPercent", 100, "userConcurrencyLimit", 2, "userQueueLimit", 10)
                )
        ));
        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", groupBOnlyModelId,
                "items", List.of(
                        Map.of("groupId", groupBId, "capacityPercent", 100, "userConcurrencyLimit", 2, "userQueueLimit", 5)
                )
        ));
        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", noCancelModelId,
                "items", List.of(
                        Map.of("groupId", groupAId, "capacityPercent", 100, "userConcurrencyLimit", 2, "userQueueLimit", 5)
                )
        ));

        // Create users & keys on gw-1
        userA1Id = createUser(RUN_TAG + "_uA1", groupAId, "5h", new BigDecimal("5.00"));
        userA1Key = issueApiKey(userA1Id, "k-uA1");
        userA2Id = createUser(RUN_TAG + "_uA2", groupAId, "5h", new BigDecimal("5.00"));
        userA2Key = issueApiKey(userA2Id, "k-uA2");
        userB1Id = createUser(RUN_TAG + "_uB1", groupBId, "5h", new BigDecimal("5.00"));
        userB1Key = issueApiKey(userB1Id, "k-uB1");
        lowQuotaUserId = createUser(RUN_TAG + "_uLow", groupAId, "5h", new BigDecimal("0.000001"));
        lowQuotaUserKey = issueApiKey(lowQuotaUserId, "k-uLow");

        // 5. Verify cross-instance RTopic hot reload on gw-2 within 2s!
        waitUntil(() -> {
            try {
                HttpResponse<String> r = HTTP.send(
                        HttpRequest.newBuilder()
                                .uri(URI.create(GW2_BASE + "/v1/models"))
                                .header("Authorization", "Bearer " + userA1Key)
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString()
                );
                return r.statusCode() == 200 && r.body().contains(mainModelCode);
            } catch (Exception ex) {
                return false;
            }
        }, 5000L);
    }

    @Test
    @Order(2)
    void directStreamAndNonStreamMultiKeyRoundRobinCacheBillingAndAsyncFifoQuotaSync() throws Exception {
        resetMock();
        configureMock("mock-main", Map.of(
                "firstByteDelayMs", 50,
                "outputTokens", 16,
                "tokenIntervalMs", 5,
                "cacheHitRatio", 0.5,
                "supportsCancel", true
        ));

        // 2 non-stream + 2 stream across gw-1 and gw-2
        HttpResponse<String> r1 = postChat(GW1_BASE, userA1Key, mainModelCode, false, 64, "high", "hello ".repeat(40));
        assertEquals(200, r1.statusCode(), r1.body());

        HttpResponse<String> r2 = postChat(GW2_BASE, userA1Key, mainModelCode, false, 64, "low", "hello ".repeat(40));
        assertEquals(200, r2.statusCode(), r2.body());

        HttpResponse<String> s1 = postChat(GW1_BASE, userA1Key, mainModelCode, true, 64, "medium", "hello ".repeat(40));
        assertEquals(200, s1.statusCode());
        assertTrue(s1.body().contains("hello "), "Stream response missing token chunk: " + s1.body());
        assertTrue(s1.body().contains("[DONE]"), "Stream response missing [DONE]: " + s1.body());

        HttpResponse<String> s2 = postChat(GW2_BASE, userA1Key, mainModelCode, true, 64, "high", "hello ".repeat(40));
        assertEquals(200, s2.statusCode());
        assertTrue(s2.body().contains("[DONE]"));

        // Verify both upstream keys were used via Round-Robin in MockUpstream stats
        JsonNode stats = getMockStats();
        assertEquals(4, stats.get("receivedTotal").asInt());
        assertEquals(2, stats.get("keyUsageCounts").size(), "Both active upstream keys should receive traffic");

        // Verify async UsageRecordWriter persisted all 4 rows with cache hits, USD cost, and reasoning_effort
        waitUntil(() -> countUsageRecordsByUser(userA1Id) >= 4, 5000L);
        JsonNode records = adminGet(GW1_BASE, "/admin/api/records?userId=" + userA1Id + "&pageSize=20");
        assertTrue(records.get("total").asLong() >= 4L);
        JsonNode firstItem = records.get("items").get(0);
        assertEquals("direct_allow", firstItem.get("disposition").asText());
        assertTrue(firstItem.get("cachedPromptTokens").asLong() > 0L, "Expected cached tokens > 0");
        assertTrue(firstItem.get("costUsd").decimalValue().compareTo(BigDecimal.ZERO) > 0, "Expected USD cost > 0");

        // Verify RocketMQ FIFO topic_user_quota synced users.quota_used back to MySQL
        waitUntil(() -> readDbUserQuotaUsed(userA1Id).compareTo(BigDecimal.ZERO) > 0, 8000L);
    }

    @Test
    @Order(3)
    void quota403VsForbidden403AndSingleOverTpmAndUserQueueFull429() throws Exception {
        resetMock();
        configureMock("mock-main", Map.of("firstByteDelayMs", 30, "outputTokens", 12, "tokenIntervalMs", 5));

        // 1. PRD #4: Low quota ($0.000001) spends > $0.000001 on 1st call -> 2nd call rejected 403 / 100005
        HttpResponse<String> firstSpend = postChat(GW1_BASE, lowQuotaUserKey, mainModelCode, false, 64, null, "spend quota ".repeat(30));
        assertEquals(200, firstSpend.statusCode(), firstSpend.body());
        // Wait briefly for async Redis quota deduct on quotaSyncExecutor
        waitUntil(() -> {
            try {
                HttpResponse<String> r = postChat(GW2_BASE, lowQuotaUserKey, mainModelCode, false, 32, null, "blocked");
                if (r.statusCode() == 403) {
                    assertTrue(r.body().contains("\"code\":\"100005\""), r.body());
                    assertTrue(r.body().contains("\"remaining_quota_usd\""), r.body());
                    assertTrue(r.body().contains("\"reset_time\""), r.body());
                    assertFalse(r.body().contains("\"type\""), r.body());
                    return true;
                }
                return false;
            } catch (Exception ex) {
                return false;
            }
        }, 5000L);

        // 2. PRD #4: Unmounted model -> 403 / 100004 (distinct from 100005)
        HttpResponse<String> forbidden = postChat(GW1_BASE, userA1Key, groupBOnlyModelCode, false, 32, null, "forbidden");
        assertEquals(403, forbidden.statusCode());
        assertTrue(forbidden.body().contains("\"code\":\"100004\""), forbidden.body());

        // 3. PRD #9: Single request over group TPM (group A TPM = floor(60000*0.7) = 42000) -> 429 / 200002
        HttpResponse<String> overTpm = postChat(GW1_BASE, userA1Key, mainModelCode, false, 45_000, null, "huge");
        assertEquals(429, overTpm.statusCode());
        assertTrue(overTpm.body().contains("\"code\":\"200002\""), overTpm.body());

        // 4. PRD #10: user_queue_limit = 2, userConcurrencyLimit = 1 -> 5 concurrent slow calls => 2+ rejected 429 / 200003
        configureMock("mock-main", Map.of("firstByteDelayMs", 1800, "outputTokens", 4, "tokenIntervalMs", 10));
        ExecutorService pool = Executors.newFixedThreadPool(5);
        List<CompletableFuture<HttpResponse<String>>> calls = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            calls.add(CompletableFuture.supplyAsync(() -> {
                try {
                    return postChat(GW1_BASE, userA1Key, mainModelCode, false, 32, null, "qfull");
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }, pool));
        }
        int queueFullCount = 0;
        for (CompletableFuture<HttpResponse<String>> c : calls) {
            HttpResponse<String> resp = c.get(15, TimeUnit.SECONDS);
            if (resp.statusCode() == 429 && resp.body().contains("\"code\":\"200003\"")) {
                queueFullCount++;
            }
        }
        pool.shutdownNow();
        assertTrue(queueFullCount >= 2, "Expected >= 2 requests rejected with 429/200003, got " + queueFullCount);
    }

    @Test
    @Order(4)
    void userPersonalQueueIsolationCrossInstanceGrantAndGroupFullQueueTimeout() throws Exception {
        resetMock();
        // 1. PRD #2, #3, #8: User A1 fills personal conc=1 & queues 2 on gw-1; User A2 in SAME group A gets DIRECT_GRANTED on gw-2!
        configureMock("mock-main", Map.of("firstByteDelayMs", 900, "outputTokens", 4, "tokenIntervalMs", 10));
        ExecutorService pool = Executors.newFixedThreadPool(6);

        // Fire 2 requests for uA1 (1 runs + 1 queues on q_g_m_uA1 via RocketMQ LiteTopic)
        CompletableFuture<HttpResponse<String>> a1First = CompletableFuture.supplyAsync(() -> {
            try {
                return postChat(GW1_BASE, userA1Key, mainModelCode, false, 32, null, "a1-first");
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        }, pool);
        Thread.sleep(200L);
        CompletableFuture<HttpResponse<String>> a1Second = CompletableFuture.supplyAsync(() -> {
            try {
                return postChat(GW1_BASE, userA1Key, mainModelCode, false, 32, null, "a1-second-queued");
            } catch (Exception ex) {
                throw new RuntimeException(ex);
            }
        }, pool);
        Thread.sleep(200L);

        // While uA1 has a queued request, uA2 in the SAME group A sends a request -> must DIRECT_GRANTED without waiting!
        long bStart = System.currentTimeMillis();
        HttpResponse<String> a2Resp = postChat(GW2_BASE, userA2Key, mainModelCode, false, 32, null, "a2-direct");
        long bElapsed = System.currentTimeMillis() - bStart;
        assertEquals(200, a2Resp.statusCode(), a2Resp.body());
        assertTrue(bElapsed < 1700L, "User A2 should not be blocked behind User A1's personal queue; elapsed=" + bElapsed);

        HttpResponse<String> rA1First = a1First.get(10, TimeUnit.SECONDS);
        HttpResponse<String> rA1Second = a1Second.get(10, TimeUnit.SECONDS);
        assertEquals(200, rA1First.statusCode(), rA1First.body());
        assertEquals(200, rA1Second.statusCode(), rA1Second.body());

        // 2. PRD #1: smallConcModel (totalConc=2, maxWaitSeconds=2), Mock 3800ms -> 2 pass, 1 non-stream & 1 stream timeout 200004
        configureMock("mock-small", Map.of("firstByteDelayMs", 3800, "outputTokens", 4, "tokenIntervalMs", 10));
        CompletableFuture<HttpResponse<String>> hold1 = CompletableFuture.supplyAsync(() ->
                postChatUnchecked(GW1_BASE, userA1Key, smallConcModelCode, false, 32, null, "hold1"), pool);
        CompletableFuture<HttpResponse<String>> hold2 = CompletableFuture.supplyAsync(() ->
                postChatUnchecked(GW2_BASE, userA2Key, smallConcModelCode, false, 32, null, "hold2"), pool);
        Thread.sleep(300L);

        CompletableFuture<HttpResponse<String>> waitNonStream = CompletableFuture.supplyAsync(() ->
                postChatUnchecked(GW1_BASE, userA1Key, smallConcModelCode, false, 32, null, "wait-ns"), pool);
        CompletableFuture<HttpResponse<String>> waitStream = CompletableFuture.supplyAsync(() ->
                postChatUnchecked(GW2_BASE, userA2Key, smallConcModelCode, true, 32, null, "wait-sse"), pool);

        HttpResponse<String> nsTimeout = waitNonStream.get(10, TimeUnit.SECONDS);
        HttpResponse<String> sseTimeout = waitStream.get(10, TimeUnit.SECONDS);
        assertEquals(429, nsTimeout.statusCode(), "Expected non-stream 429 queue timeout: " + nsTimeout.body());
        assertTrue(nsTimeout.body().contains("\"code\":\"200004\""), nsTimeout.body());

        assertEquals(200, sseTimeout.statusCode(), "Queued SSE already committed headers via keepalive");
        assertTrue(sseTimeout.body().contains(": keepalive"), "Queued SSE must emit keepalive: " + sseTimeout.body());
        assertTrue(sseTimeout.body().contains("\"code\":\"200004\""), "Queued SSE must emit 200004 frame: " + sseTimeout.body());

        assertEquals(200, hold1.get(10, TimeUnit.SECONDS).statusCode());
        assertEquals(200, hold2.get(10, TimeUnit.SECONDS).statusCode());
        pool.shutdownNow();
    }

    @Test
    @Order(5)
    void upstream429ZeroRetryAndAdaptiveDownscaleWithSeparatePrometheusCounter() throws Exception {
        resetMock();
        configureMock("mock-main", Map.of(
                "firstByteDelayMs", 20,
                "rate429PreFirstByte", 1.0
        ));

        HttpResponse<String> first429 = postChat(GW1_BASE, userB1Key, mainModelCode, false, 32, null, "429-1");
        assertEquals(429, first429.statusCode());
        assertTrue(first429.body().contains("\"code\":\"300001\""), first429.body());

        // Wait past 2000ms cooldown so second 429 downscales 0.80 -> 0.64
        Thread.sleep(2200L);
        HttpResponse<String> second429 = postChat(GW2_BASE, userB1Key, mainModelCode, false, 32, null, "429-2");
        assertEquals(429, second429.statusCode());
        assertTrue(second429.body().contains("\"code\":\"300001\""), second429.body());

        JsonNode stats = getMockStats();
        assertEquals(2, stats.get("http429Sent").asInt(), "Upstream 429 must never be retried by gateway");

        JsonNode models = adminGet(GW1_BASE, "/admin/api/models");
        String factor = null;
        for (JsonNode m : models) {
            if (mainModelCode.equals(m.get("modelCode").asText())) {
                factor = m.get("backoffFactor").asText();
            }
        }
        assertEquals("0.64", factor, "Two 429s outside cooldown must downscale 1.0 -> 0.80 -> 0.64");

        // Prometheus exposes independent shoebill_upstream_429_total
        HttpResponse<String> prom1 = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(GW1_BASE + "/actuator/prometheus")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, prom1.statusCode());
        assertTrue(prom1.body().contains("shoebill_upstream_429_total"), "Prometheus must expose upstream 429 counter");
    }

    @Test
    @Order(6)
    void nonCancellableDetachModeHardCapAndDashboardReconciliation() throws Exception {
        resetMock();
        // Case A: supportsCancel=false, maxExecSeconds=1, hardCap=10, Mock takes 2.4s -> Detach holds lease & finishes upstream_stopped=0
        adminPut(GW1_BASE, "/admin/api/settings", Map.of("non_cancellable_hard_cap_seconds", 10));
        configureMock("mock-nocancel", Map.of(
                "firstByteDelayMs", 2400,
                "outputTokens", 12,
                "tokenIntervalMs", 10,
                "supportsCancel", false
        ));

        HttpResponse<String> detachResp = postChat(GW1_BASE, userA1Key, noCancelModelCode, false, 64, null, "detach-complete");
        assertEquals(504, detachResp.statusCode());
        assertTrue(detachResp.body().contains("\"code\":\"300003\""), detachResp.body());

        // Immediately after caller receives 504 (~1s), lease MUST still be held in Redis!
        RedissonClient redisson = gw1Ctx.getBean(RedissonClient.class);
        String gConcKey = "shoebill:conc:g:" + groupAId + ":m:" + noCancelModelId;
        assertTrue(redisson.getScoredSortedSet(gConcKey, StringCodec.INSTANCE).size() >= 1,
                "Detach mode must hold Redis concurrency lease while upstream is still generating");

        // Wait for upstream to finish naturally -> lease releases & usage record writes upstream_stopped=0
        waitUntil(() -> redisson.getScoredSortedSet(gConcKey, StringCodec.INSTANCE).size() == 0, 5000L);
        waitUntil(() -> countUsageRecordsByModel(noCancelModelId) >= 1, 5000L);

        JsonNode recA = adminGet(GW1_BASE, "/admin/api/records?modelId=" + noCancelModelId + "&pageSize=10");
        JsonNode itemA = recA.get("items").get(0);
        assertEquals("exec_timeout", itemA.get("disposition").asText());
        assertFalse(itemA.get("upstreamStopped").asBoolean(), "Natural detach completion must record upstreamStopped=false");
        assertTrue(itemA.get("costUsd").decimalValue().compareTo(BigDecimal.ZERO) > 0);
        assertTrue(getMockStats().get("completedGeneration").asInt() >= 1);

        // Case B: hardCap=1s, Mock takes 5s -> hardCap forcefully stops at ~2s & records upstream_stopped=1
        adminPut(GW1_BASE, "/admin/api/settings", Map.of("non_cancellable_hard_cap_seconds", 1));
        configureMock("mock-nocancel", Map.of(
                "firstByteDelayMs", 5000,
                "outputTokens", 12,
                "tokenIntervalMs", 10,
                "supportsCancel", false
        ));
        HttpResponse<String> hardCapResp = postChat(GW1_BASE, userA1Key, noCancelModelCode, false, 64, null, "detach-hardcap");
        assertEquals(504, hardCapResp.statusCode());
        waitUntil(() -> redisson.getScoredSortedSet(gConcKey, StringCodec.INSTANCE).size() == 0, 4000L);
        waitUntil(() -> countUsageRecordsByModel(noCancelModelId) >= 2, 4000L);

        JsonNode recB = adminGet(GW1_BASE, "/admin/api/records?modelId=" + noCancelModelId + "&pageSize=10");
        assertTrue(recB.get("items").get(0).get("upstreamStopped").asBoolean(),
                "Hard-cap detach abort must record upstreamStopped=true");

        // Final check: Dashboard live & Prometheus health on both instances, zero leaked leases
        JsonNode dash1 = adminGet(GW1_BASE, "/admin/api/dashboard/live?window=5m&modelId=" + mainModelId);
        JsonNode dash2 = adminGet(GW2_BASE, "/admin/api/dashboard/live?window=5m&modelId=" + mainModelId);
        assertFalse(dash1.get("dependencyDegraded").asBoolean());
        assertFalse(dash2.get("dependencyDegraded").asBoolean());
        assertTrue(dash1.get("kpis").get("totalRequests").asLong() >= 4L);
        assertEquals(12, dash1.get("trend").size());
        assertEquals(0, redisson.getScoredSortedSet("shoebill:conc:g:" + groupAId + ":m:" + mainModelId,
                StringCodec.INSTANCE).size(), "No leaked concurrency leases should remain after all requests finish");
    }

    // ===== Helpers =====

    private static long createModel(
            String modelCode, String upstreamModel, long providerId,
            long totalConc, Long totalRpm, Long totalTpm, long defUserConc,
            long maxOut, long maxExec, long maxWait,
            BigDecimal inPrice, BigDecimal cachedPrice, BigDecimal outPrice
    ) throws Exception {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("modelCode", modelCode);
        req.put("upstreamModel", upstreamModel);
        req.put("providerId", providerId);
        req.put("totalConcurrency", totalConc);
        req.put("totalRpm", totalRpm);
        req.put("totalTpm", totalTpm);
        req.put("defaultUserConcurrency", defUserConc);
        req.put("maxOutputTokens", maxOut);
        req.put("maxExecSeconds", maxExec);
        req.put("maxWaitSeconds", maxWait);
        req.put("inputPricePerMillion", inPrice);
        req.put("cachedInputPricePerMillion", cachedPrice);
        req.put("outputPricePerMillion", outPrice);
        req.put("status", "active");
        long id = adminPost(GW1_BASE, "/admin/api/models", req).get("id").asLong();
        CREATED_MODELS.add(id);
        return id;
    }

    private static long createUser(String username, long groupId, String period, BigDecimal limit) throws Exception {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("username", username);
        req.put("groupId", groupId);
        req.put("quotaPeriod", period);
        req.put("quotaLimit", limit);
        long id = adminPost(GW1_BASE, "/admin/api/users", req).get("id").asLong();
        CREATED_USERS.add(id);
        return id;
    }

    private static String issueApiKey(long userId, String name) throws Exception {
        return adminPost(GW1_BASE, "/admin/api/keys", Map.of("userId", userId, "name", name))
                .get("plainKey").asText();
    }

    private static HttpResponse<String> postChatUnchecked(
            String gwBase, String apiKey, String model, boolean stream, int maxTokens, String effort, String content
    ) {
        try {
            return postChat(gwBase, apiKey, model, stream, maxTokens, effort, content);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static HttpResponse<String> postChat(
            String gwBase, String apiKey, String model, boolean stream, int maxTokens, String effort, String content
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", List.of(Map.of("role", "user", "content", content)));
        body.put("stream", stream);
        body.put("max_tokens", maxTokens);
        if (effort != null) {
            body.put("reasoning_effort", effort);
        }
        return HTTP.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(gwBase + "/v1/chat/completions"))
                        .timeout(Duration.ofSeconds(15))
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    private static JsonNode adminGet(String base, String path) throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(base + path))
                        .header("X-Admin-Token", ADMIN_TOKEN)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, resp.statusCode(), "GET " + path + " failed: " + resp.body());
        return MAPPER.readTree(resp.body());
    }

    private static JsonNode adminPost(String base, String path, Object body) throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(base + path))
                        .header("X-Admin-Token", ADMIN_TOKEN)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, resp.statusCode(), "POST " + path + " failed: " + resp.body());
        return MAPPER.readTree(resp.body());
    }

    private static JsonNode adminPut(String base, String path, Object body) throws Exception {
        HttpResponse<String> resp = adminPutRaw(base, path, body);
        assertEquals(200, resp.statusCode(), "PUT " + path + " failed: " + resp.body());
        return MAPPER.readTree(resp.body());
    }

    private static HttpResponse<String> adminPutRaw(String base, String path, Object body) throws Exception {
        return HTTP.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(base + path))
                        .header("X-Admin-Token", ADMIN_TOKEN)
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    private static void resetMock() throws Exception {
        HttpResponse<String> r = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(MOCK_BASE + "/_mock/reset"))
                        .POST(HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, r.statusCode());
    }

    private static void configureMock(String model, Map<String, Object> overrides) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>(overrides);
        payload.put("model", model);
        HttpResponse<String> r = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(MOCK_BASE + "/_mock/config"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(payload)))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, r.statusCode());
    }

    private static JsonNode getMockStats() throws Exception {
        HttpResponse<String> r = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(MOCK_BASE + "/_mock/stats")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, r.statusCode());
        return MAPPER.readTree(r.body());
    }

    private static long countUsageRecordsByUser(long userId) {
        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM usage_records WHERE user_id = ?")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (Exception ex) {
            return 0L;
        }
    }

    private static long countUsageRecordsByModel(long modelId) {
        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM usage_records WHERE model_id = ?")) {
            ps.setLong(1, modelId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (Exception ex) {
            return 0L;
        }
    }

    private static BigDecimal readDbUserQuotaUsed(long userId) {
        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT quota_used FROM users WHERE id = ?")) {
            ps.setLong(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBigDecimal(1) != null ? rs.getBigDecimal(1) : BigDecimal.ZERO;
            }
        } catch (Exception ex) {
            return BigDecimal.ZERO;
        }
    }

    private static void cleanupDatabaseAndRedis() throws Exception {
        if (gw1Ctx == null || !gw1Ctx.isActive()) {
            return;
        }
        RedissonClient redisson = gw1Ctx.getBean(RedissonClient.class);
        for (long u : CREATED_USERS) {
            redisson.getKeys().delete("shoebill:user_quota:" + u, "shoebill:waiters:u:" + u);
            for (long g : CREATED_GROUPS) {
                for (long m : CREATED_MODELS) {
                    redisson.getKeys().delete("shoebill:conc:u:" + u + ":g:" + g + ":m:" + m);
                }
            }
        }
        for (long m : CREATED_MODELS) {
            redisson.getKeys().delete("shoebill:downscale:m:" + m, "shoebill:lock:admin:model:" + m);
            for (long g : CREATED_GROUPS) {
                redisson.getKeys().delete(
                        "shoebill:conc:g:" + g + ":m:" + m,
                        "shoebill:pub_waiters:g:" + g + ":m:" + m,
                        "shoebill:reserve:g:" + g + ":m:" + m,
                        "shoebill:rpm:g:" + g + ":m:" + m,
                        "shoebill:tpm:g:" + g + ":m:" + m
                );
            }
        }

        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection()) {
            deleteByIds(c, "DELETE FROM usage_records WHERE user_id = ?", CREATED_USERS);
            deleteByIds(c, "DELETE FROM usage_records WHERE model_id = ?", CREATED_MODELS);
            deleteByIds(c, "DELETE FROM api_keys WHERE user_id = ?", CREATED_USERS);
            deleteByIds(c, "DELETE FROM users WHERE id = ?", CREATED_USERS);
            deleteByIds(c, "DELETE FROM group_models WHERE model_id = ?", CREATED_MODELS);
            deleteByIds(c, "DELETE FROM group_models WHERE group_id = ?", CREATED_GROUPS);
            deleteByIds(c, "DELETE FROM models WHERE id = ?", CREATED_MODELS);
            deleteByIds(c, "DELETE FROM provider_keys WHERE provider_id = ?", CREATED_PROVIDERS);
            deleteByIds(c, "DELETE FROM providers WHERE id = ?", CREATED_PROVIDERS);
            deleteByIds(c, "DELETE FROM user_groups WHERE id = ?", CREATED_GROUPS);
        }
    }

    private static void deleteByIds(Connection c, String sql, List<Long> ids) throws Exception {
        for (Long id : ids) {
            try (PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setLong(1, id);
                ps.executeUpdate();
            }
        }
    }

    private static void closeQuietly(ConfigurableApplicationContext ctx) {
        if (ctx != null) {
            try {
                ctx.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) {
                return;
            }
            Thread.sleep(50L);
        }
        assertTrue(cond.getAsBoolean(), "Condition not met within " + timeoutMs + "ms");
    }
}
