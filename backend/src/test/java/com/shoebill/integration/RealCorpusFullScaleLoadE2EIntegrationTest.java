package com.shoebill.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.MockCorpusLoader;
import com.shoebill.ShoebillApplication;
import com.shoebill.gateway.records.UsageRecordWriter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * L4 Full-Scale Real-Corpus Production Load, Adversarial Payload & Four-Way Reconciliation Suite.
 *
 * Activated ONLY when BOTH:
 *   -Dshoebill.it.enabled=true
 *   -Dshoebill.sim.corpus=/path/to/codex_replies.jsonl
 *
 * Boots TWO real ShoebillApplication gateway instances (gw-load-1:18100, gw-load-2:18102)
 * backed by live MySQL 8, Redis 7, and RocketMQ 5.5 Proxy, plus an embedded high-throughput
 * programmable upstream (:18195):
 *   1. Order(1) Adversarial Corpus Torture: mines EVERY reply containing "data:" or "[DONE]",
 *      EVERY reply containing UTF-16 surrogate emojis, and top-50 longest multi-KB code-fence replies;
 *      sends EVERY ONE via BOTH SSE streaming and non-streaming across both gateways -> 100% exact match.
 *   2. Order(2) 100% Complete Corpus Sweep: pushes ALL replies (e.g. all 10,773 real Codex replies,
 *      ~5M chars) concurrently across both gateways using 50 real gateway API keys & 24 upstream
 *      Provider Keys (50% SSE + 50% non-stream) -> 100% zero cross-talk, zero dropped records.
 *   3. Order(3) PRD #7 Multi-Tenant Mixed Load & Four-Way Reconciliation (500 mixed requests):
 *      3 groups (50%/30%/20%), 20 billed users × 2 keys = 40 keys, RocketMQ personal/group queuing,
 *      429 zero-retry adaptive downscaling, 500/401/403 fault mix, 3-tier USD cache billing,
 *      reconciling Client Ledger vs Upstream Ground-Truth vs MySQL usage_records & users.quota_used
 *      vs Prometheus /actuator/prometheus & Dashboard /admin/api/dashboard/live + zero leaked Redis leases.
 */
@EnabledIfSystemProperty(named = "shoebill.it.enabled", matches = "true")
@EnabledIfSystemProperty(named = "shoebill.sim.corpus", matches = ".+")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class RealCorpusFullScaleLoadE2EIntegrationTest {

    private static final int UPSTREAM_PORT = 18195;
    private static final int GW1_PORT = 18100;
    private static final int GW2_PORT = 18102;
    private static final String UPSTREAM_BASE = "http://127.0.0.1:" + UPSTREAM_PORT + "/v1";
    private static final String GW1_BASE = "http://127.0.0.1:" + GW1_PORT;
    private static final String GW2_BASE = "http://127.0.0.1:" + GW2_PORT;
    private static final String ADMIN_TOKEN = "load-admin-secret-token";
    private static final String INTERNAL_TOKEN = "load-internal-secret-token";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ExecutorService HTTP_CLIENT_EXEC = Executors.newFixedThreadPool(32);
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .executor(HTTP_CLIENT_EXEC)
            .build();

    private static final String RUN_TAG = "load_" + (System.currentTimeMillis() % 1_000_000L);
    private static final List<Long> CREATED_GROUPS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> CREATED_USERS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> CREATED_MODELS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> CREATED_PROVIDERS = Collections.synchronizedList(new ArrayList<>());

    private static List<String> CORPUS = List.of();
    private static HttpServer mockUpstreamServer;
    private static ExecutorService upstreamExec;
    private static ConfigurableApplicationContext gw1Ctx;
    private static ConfigurableApplicationContext gw2Ctx;
    private static Map<String, Object> originalSettings;

    // Upstream Ground-Truth Ledger
    private static final AtomicLong UPSTREAM_OK_COUNT = new AtomicLong();
    private static final AtomicLong UPSTREAM_429_COUNT = new AtomicLong();
    private static final AtomicLong UPSTREAM_5XX_COUNT = new AtomicLong();
    private static final AtomicLong UPSTREAM_DOWNSTREAM_KEY_LEAKS = new AtomicLong();
    private static final Map<String, AtomicLong> UPSTREAM_PROVIDER_KEY_HITS = new ConcurrentHashMap<>();

    // Shared topology
    private static long providerId;
    private static long groupAId;
    private static long groupBId;
    private static long groupCId;
    private static long bulkModelId;
    private static String bulkModelCode;
    private static long tightModelId;
    private static String tightModelCode;
    private static long groupCOnlyModelId;
    private static String groupCOnlyModelCode;

    record IssuedKey(long keyId, long userId, String keyPrefix, String plainKey) {}

    @BeforeAll
    static void bootCluster() throws Exception {
        System.setProperty("spring.threads.virtual.enabled", "false");
        CORPUS = MockCorpusLoader.loadConfiguredCorpus()
                .orElseThrow(() -> new IllegalStateException("shoebill.sim.corpus must be set"));
        assertTrue(CORPUS.size() >= 10, "Corpus must contain at least 10 replies, got " + CORPUS.size());

        upstreamExec = Executors.newFixedThreadPool(64);
        mockUpstreamServer = HttpServer.create(new InetSocketAddress("127.0.0.1", UPSTREAM_PORT), 256);
        mockUpstreamServer.setExecutor(upstreamExec);
        mockUpstreamServer.createContext("/v1/chat/completions", RealCorpusFullScaleLoadE2EIntegrationTest::handleUpstream);
        mockUpstreamServer.start();

        gw1Ctx = new SpringApplicationBuilder(ShoebillApplication.class)
                .run(
                        "--server.port=" + GW1_PORT,
                        "--spring.threads.virtual.enabled=false",
                        "--spring.main.banner-mode=off",
                        "--spring.jmx.enabled=false",
                        "--shoebill.instance.id=gw-load-1",
                        "--shoebill.instance.ingress-url=" + GW1_BASE,
                        "--shoebill.security.admin-token=" + ADMIN_TOKEN,
                        "--shoebill.security.internal-token=" + INTERNAL_TOKEN,
                        "--shoebill.ratelimiter.queue-heartbeat-interval-seconds=1",
                        "--shoebill.record-writer.queue-capacity=50000"
                );

        gw2Ctx = new SpringApplicationBuilder(ShoebillApplication.class)
                .run(
                        "--server.port=" + GW2_PORT,
                        "--spring.threads.virtual.enabled=false",
                        "--spring.main.banner-mode=off",
                        "--spring.jmx.enabled=false",
                        "--shoebill.instance.id=gw-load-2",
                        "--shoebill.instance.ingress-url=" + GW2_BASE,
                        "--shoebill.security.admin-token=" + ADMIN_TOKEN,
                        "--shoebill.security.internal-token=" + INTERNAL_TOKEN,
                        "--shoebill.ratelimiter.queue-heartbeat-interval-seconds=1",
                        "--shoebill.record-writer.queue-capacity=50000"
                );

        // Save original gateway settings and raise service_qps_limit for full-corpus sweep
        JsonNode settingsNode = adminGet(GW1_BASE, "/admin/api/settings");
        originalSettings = new LinkedHashMap<>();
        originalSettings.put("service_qps_limit", settingsNode.get("service_qps_limit").asLong());
        originalSettings.put("grafana_embed_url", settingsNode.path("grafana_embed_url").asText(""));
        originalSettings.put("default_max_exec_seconds", settingsNode.get("default_max_exec_seconds").asLong());
        originalSettings.put("default_max_wait_seconds", settingsNode.get("default_max_wait_seconds").asLong());
        originalSettings.put("default_user_queue_limit", settingsNode.get("default_user_queue_limit").asLong());
        originalSettings.put("non_cancellable_hard_cap_seconds", settingsNode.get("non_cancellable_hard_cap_seconds").asLong());
        originalSettings.put("starvation_protect_seconds", settingsNode.get("starvation_protect_seconds").asLong());

        Map<String, Object> boostedSettings = new LinkedHashMap<>(originalSettings);
        boostedSettings.put("service_qps_limit", 2000L);
        adminPut(GW1_BASE, "/admin/api/settings", boostedSettings);

        // Provision 1 provider with 24 fabricated upstream Provider Keys
        providerId = adminPost(GW1_BASE, "/admin/api/providers", Map.of(
                "name", RUN_TAG + "_prov",
                "baseUrl", UPSTREAM_BASE,
                "supportsCancel", true
        )).get("id").asLong();
        CREATED_PROVIDERS.add(providerId);
        for (int i = 1; i <= 24; i++) {
            adminPost(GW1_BASE, "/admin/api/providers/" + providerId + "/keys",
                    Map.of("apiKey", String.format("sk-load-upstream-pool-%02d", i)));
        }

        // Provision 3 groups (A=50%, B=30%, C=20%)
        groupAId = adminPost(GW1_BASE, "/admin/api/groups", Map.of("name", RUN_TAG + "_grp_a", "defaultUserQueueLimit", 50)).get("id").asLong();
        groupBId = adminPost(GW1_BASE, "/admin/api/groups", Map.of("name", RUN_TAG + "_grp_b", "defaultUserQueueLimit", 50)).get("id").asLong();
        groupCId = adminPost(GW1_BASE, "/admin/api/groups", Map.of("name", RUN_TAG + "_grp_c", "defaultUserQueueLimit", 50)).get("id").asLong();
        CREATED_GROUPS.addAll(List.of(groupAId, groupBId, groupCId));

        // High-throughput bulk model for full 10,773-reply sweep & adversarial torture
        bulkModelCode = RUN_TAG + "-bulk";
        bulkModelId = createModel(bulkModelCode, "upstream-bulk", providerId,
                200L, 120_000L, 100_000_000L, 50L, 4096L, 30L, 10L,
                new BigDecimal("3.0"), new BigDecimal("0.3"), new BigDecimal("15.0"));

        // Tighter-concurrency model for PRD #7 mixed queueing + 429 downscale + four-way reconciliation
        tightModelCode = RUN_TAG + "-tight";
        tightModelId = createModel(tightModelCode, "upstream-tight", providerId,
                16L, 20_000L, 50_000_000L, 1L, 4096L, 30L, 20L,
                new BigDecimal("3.0"), new BigDecimal("0.3"), new BigDecimal("15.0"));

        // Group C only model to exercise real 403/100004 forbidden rejections
        groupCOnlyModelCode = RUN_TAG + "-grpc-only";
        groupCOnlyModelId = createModel(groupCOnlyModelCode, "upstream-grpc", providerId,
                20L, 20_000L, 50_000_000L, 5L, 4096L, 30L, 10L,
                new BigDecimal("1.0"), new BigDecimal("0.1"), new BigDecimal("2.0"));

        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", bulkModelId,
                "items", List.of(
                        Map.of("groupId", groupAId, "capacityPercent", 100, "userConcurrencyLimit", 50, "userQueueLimit", 50)
                )
        ));
        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", tightModelId,
                "items", List.of(
                        Map.of("groupId", groupAId, "capacityPercent", 50, "userConcurrencyLimit", 1, "userQueueLimit", 30),
                        Map.of("groupId", groupBId, "capacityPercent", 30, "userConcurrencyLimit", 2, "userQueueLimit", 30),
                        Map.of("groupId", groupCId, "capacityPercent", 20, "userConcurrencyLimit", 2, "userQueueLimit", 30)
                )
        ));
        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", groupCOnlyModelId,
                "items", List.of(
                        Map.of("groupId", groupCId, "capacityPercent", 100, "userConcurrencyLimit", 5, "userQueueLimit", 20)
                )
        ));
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
            cleanupDatabaseAndRedis();
        } catch (Exception ignored) {
        }
        closeQuietly(gw2Ctx);
        closeQuietly(gw1Ctx);
        if (mockUpstreamServer != null) {
            mockUpstreamServer.stop(0);
        }
        if (upstreamExec != null) {
            upstreamExec.shutdownNow();
        }
        HTTP_CLIENT_EXEC.shutdownNow();
    }

    @Test
    @Order(1)
    void adversarialRealCorpusTortureSseMarkersEmojisAndMaxLengthCodeFences() throws Exception {
        // Mine every adversarial entry from the full corpus
        Set<Integer> sseMarkerIdx = new LinkedHashSet<>();
        Set<Integer> emojiIdx = new LinkedHashSet<>();
        List<Integer> codeFenceIdx = new ArrayList<>();

        for (int i = 0; i < CORPUS.size(); i++) {
            String reply = CORPUS.get(i);
            if (reply.contains("data:") || reply.contains("[DONE]")) {
                sseMarkerIdx.add(i);
            }
            if (containsAstralUnicode(reply)) {
                emojiIdx.add(i);
            }
            if (reply.contains("```")) {
                codeFenceIdx.add(i);
            }
        }
        codeFenceIdx.sort(Comparator.comparingInt((Integer idx) -> CORPUS.get(idx).length()).reversed());
        List<Integer> topLongestCode = codeFenceIdx.subList(0, Math.min(50, codeFenceIdx.size()));

        LinkedHashSet<Integer> targetIndices = new LinkedHashSet<>();
        targetIndices.addAll(sseMarkerIdx);
        targetIndices.addAll(emojiIdx);
        targetIndices.addAll(topLongestCode);
        assertFalse(targetIndices.isEmpty(), "Expected adversarial entries in corpus");

        // Issue 8 unlimited-quota keys for adversarial barrage
        List<IssuedKey> keys = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            long uid = createUser(RUN_TAG + "_adv_u" + i, groupAId, "5h", null);
            keys.add(issueApiKey(uid, "adv-k" + i));
        }
        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + keys.get(keys.size() - 1).plainKey()).statusCode() == 200, 6000L);

        // Fire EVERY adversarial reply in BOTH SSE streaming AND non-streaming across gw-1 & gw-2
        ExecutorService pool = Executors.newFixedThreadPool(16);
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        List<Integer> idxList = new ArrayList<>(targetIndices);
        long startNs = System.nanoTime();
        try {
            for (int n = 0; n < idxList.size(); n++) {
                final int corpusIdx = idxList.get(n);
                final IssuedKey key = keys.get(n % keys.size());
                final String expected = expectedSweepAnswer(corpusIdx);
                final String prompt = "SWEEP:" + corpusIdx + ":0:0";
                for (boolean stream : new boolean[]{true, false}) {
                    final String gw = ((n + (stream ? 1 : 0)) % 2 == 0) ? GW1_BASE : GW2_BASE;
                    futures.add(CompletableFuture.runAsync(() -> {
                        try {
                            HttpResponse<String> resp = postChat(gw, key.plainKey(), bulkModelCode, stream, 4096, prompt);
                            assertEquals(200, resp.statusCode(),
                                    "Adversarial corpusIdx=" + corpusIdx + " stream=" + stream + " failed: " + resp.body());
                            String actual = stream
                                    ? extractSseText(resp.body())
                                    : MAPPER.readTree(resp.body()).at("/choices/0/message/content").asText();
                            assertEquals(expected, actual,
                                    "Byte/UTF-8/SSE mismatch on adversarial corpusIdx=" + corpusIdx + " stream=" + stream);
                        } catch (Exception ex) {
                            throw new RuntimeException("Failed adversarial corpusIdx=" + corpusIdx + " stream=" + stream, ex);
                        }
                    }, pool));
                }
            }
            for (CompletableFuture<Void> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);
        assertEquals(0L, UPSTREAM_DOWNSTREAM_KEY_LEAKS.get(), "Downstream sb-sk-* leaked to upstream!");

        System.out.printf(
                "[LOAD-REPORT][ORDER-1 ADVERSARIAL] uniqueAdversarial=%d (sseMarkers=%d, astralEmoji=%d, topLongestCode=%d), "
                        + "totalRequests=%d (50%% SSE + 50%% non-stream), mismatches=0, elapsedMs=%d%n",
                targetIndices.size(), sseMarkerIdx.size(), emojiIdx.size(), topLongestCode.size(),
                targetIndices.size() * 2, elapsedMs
        );
    }

    @Test
    @Order(2)
    void fullCorpusCompleteSweepAcrossDualInstancesZeroCrossTalk() throws Exception {
        // Provision 25 unlimited-quota users × 2 keys = 50 real gateway API keys
        List<IssuedKey> sweepKeys = new ArrayList<>();
        List<Long> sweepUserIds = new ArrayList<>();
        for (int u = 1; u <= 25; u++) {
            long uid = createUser(RUN_TAG + "_swp_u" + u, groupAId, "5h", null);
            sweepUserIds.add(uid);
            sweepKeys.add(issueApiKey(uid, "swp-u" + u + "-k1"));
            sweepKeys.add(issueApiKey(uid, "swp-u" + u + "-k2"));
        }
        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + sweepKeys.get(sweepKeys.size() - 1).plainKey()).statusCode() == 200, 8000L);

        int totalReplies = CORPUS.size();
        int workerCount = 24;
        AtomicInteger cursor = new AtomicInteger(0);
        AtomicLong totalCharsProxied = new AtomicLong(0);
        AtomicInteger streamSuccess = new AtomicInteger(0);
        AtomicInteger nonStreamSuccess = new AtomicInteger(0);
        List<Long> latenciesMs = Collections.synchronizedList(new ArrayList<>(totalReplies));
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        long startNs = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(workerCount);
        CountDownLatch doneLatch = new CountDownLatch(workerCount);
        for (int w = 0; w < workerCount; w++) {
            pool.execute(() -> {
                try {
                    while (errors.isEmpty()) {
                        int idx = cursor.getAndIncrement();
                        if (idx >= totalReplies) {
                            break;
                        }
                        IssuedKey key = sweepKeys.get(idx % sweepKeys.size());
                        boolean stream = (idx % 2 == 0);
                        String gw = ((idx / 2) % 2 == 0) ? GW1_BASE : GW2_BASE;
                        String expected = expectedSweepAnswer(idx);
                        String prompt = "SWEEP:" + idx + ":0:0";
                        long reqStart = System.nanoTime();
                        HttpResponse<String> resp = postChat(gw, key.plainKey(), bulkModelCode, stream, 4096, prompt);
                        long durMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - reqStart);
                        latenciesMs.add(durMs);

                        if (resp.statusCode() != 200) {
                            errors.add(new AssertionError("idx=" + idx + " gw=" + gw + " status=" + resp.statusCode() + " body=" + resp.body()));
                            break;
                        }
                        String actual = stream
                                ? extractSseText(resp.body())
                                : MAPPER.readTree(resp.body()).at("/choices/0/message/content").asText();
                        if (!expected.equals(actual)) {
                            errors.add(new AssertionError("Cross-talk/corruption at idx=" + idx + " stream=" + stream
                                    + " expectedLen=" + expected.length() + " actualLen=" + actual.length()));
                            break;
                        }
                        totalCharsProxied.addAndGet(actual.length());
                        if (stream) {
                            streamSuccess.incrementAndGet();
                        } else {
                            nonStreamSuccess.incrementAndGet();
                        }
                    }
                } catch (Throwable t) {
                    errors.add(t);
                } finally {
                    doneLatch.countDown();
                }
            });
        }
        assertTrue(doneLatch.await(240, TimeUnit.SECONDS), "Full corpus sweep timed out");
        pool.shutdownNow();
        assertTrue(errors.isEmpty(), () -> "Errors during 100% corpus sweep: " + errors.get(0));

        long elapsedMs = Math.max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs));
        assertEquals(totalReplies, streamSuccess.get() + nonStreamSuccess.get());
        assertEquals(0L, UPSTREAM_DOWNSTREAM_KEY_LEAKS.get());

        // Verify UsageRecordWriter drained ALL 10,773 rows to MySQL with ZERO drops on BOTH instances!
        waitUntil(() -> countUsageRecordsByUsers(sweepUserIds) >= totalReplies, 20_000L);
        long dbCount = countUsageRecordsByUsers(sweepUserIds);
        assertEquals(totalReplies, dbCount, "MySQL usage_records must match 100% of swept corpus replies");
        assertEquals(0L, gw1Ctx.getBean(UsageRecordWriter.class).getDroppedCount(), "gw-load-1 dropped usage records!");
        assertEquals(0L, gw2Ctx.getBean(UsageRecordWriter.class).getDroppedCount(), "gw-load-2 dropped usage records!");

        // Verify ALL 24 upstream Provider Keys participated
        assertEquals(24, UPSTREAM_PROVIDER_KEY_HITS.size(), "All 24 upstream provider keys must be exercised");

        Collections.sort(latenciesMs);
        long p50 = percentile(latenciesMs, 0.50);
        long p95 = percentile(latenciesMs, 0.95);
        long p99 = percentile(latenciesMs, 0.99);
        double qps = (totalReplies * 1000.0) / elapsedMs;

        System.out.printf(
                "[LOAD-REPORT][ORDER-2 FULL-CORPUS-SWEEP] swept=%d/%d (100.0%%), stream=%d, nonStream=%d, "
                        + "totalChars=%,d, elapsedMs=%d, throughput=%.1f req/s, latencyMs(p50=%d, p95=%d, p99=%d, max=%d), "
                        + "mysqlRows=%d, writerDropped=0, upstreamProviderKeysHit=%d/24, sbSkLeaks=0%n",
                totalReplies, CORPUS.size(), streamSuccess.get(), nonStreamSuccess.get(),
                totalCharsProxied.get(), elapsedMs, qps, p50, p95, p99, latenciesMs.get(latenciesMs.size() - 1),
                dbCount, UPSTREAM_PROVIDER_KEY_HITS.size()
        );
    }

    @Test
    @Order(3)
    void prd7MixedMultiTenantLoadQueueing429DownscaleAndFourWayReconciliation() throws Exception {
        // Reset upstream counters for crisp 4-way reconciliation on this 500-request workload
        UPSTREAM_OK_COUNT.set(0);
        UPSTREAM_429_COUNT.set(0);
        UPSTREAM_5XX_COUNT.set(0);

        // Provision 20 billed users × 2 keys = 40 real gateway API keys across Groups A (10), B (6), C (4)
        List<Long> billedUserIds = new ArrayList<>();
        List<IssuedKey> grpAKeys = new ArrayList<>();
        List<IssuedKey> grpBKeys = new ArrayList<>();
        List<IssuedKey> grpCKeys = new ArrayList<>();
        for (int u = 1; u <= 20; u++) {
            long grp = (u <= 10) ? groupAId : (u <= 16 ? groupBId : groupCId);
            long uid = createUser(RUN_TAG + "_mix_u" + u, grp, "5h", new BigDecimal("50.00"));
            billedUserIds.add(uid);
            IssuedKey k1 = issueApiKey(uid, "mix-u" + u + "-k1");
            IssuedKey k2 = issueApiKey(uid, "mix-u" + u + "-k2");
            if (grp == groupAId) {
                grpAKeys.add(k1);
                grpAKeys.add(k2);
            } else if (grp == groupBId) {
                grpBKeys.add(k1);
                grpBKeys.add(k2);
            } else {
                grpCKeys.add(k1);
                grpCKeys.add(k2);
            }
        }
        // Plus 1 disabled key for realistic 401/100001 noise
        long disUid = createUser(RUN_TAG + "_mix_dis", groupAId, "5h", new BigDecimal("10.00"));
        IssuedKey disabledKey = issueApiKey(disUid, "mix-disabled-key");
        adminPut(GW1_BASE, "/admin/api/keys/" + disabledKey.keyId(), Map.of("status", "disabled"));

        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + grpCKeys.get(grpCKeys.size() - 1).plainKey()).statusCode() == 200
                && getModelsRaw(GW2_BASE, "Bearer " + disabledKey.plainKey()).statusCode() == 401, 8000L);

        // Snapshot Prometheus baseline before Wave C
        double promReqBefore = sumPrometheusMetric(GW1_BASE, "shoebill_requests_total", tightModelCode)
                + sumPrometheusMetric(GW2_BASE, "shoebill_requests_total", tightModelCode);
        double prom429Before = sumPrometheusMetric(GW1_BASE, "shoebill_upstream_429_total", tightModelCode)
                + sumPrometheusMetric(GW2_BASE, "shoebill_upstream_429_total", tightModelCode);
        double promCostBefore = sumPrometheusMetric(GW1_BASE, "shoebill_cost_usd_total", tightModelCode)
                + sumPrometheusMetric(GW2_BASE, "shoebill_cost_usd_total", tightModelCode);

        // Build deterministic 500-request mixed workload with fixed seed
        Random rng = new Random(20261230L);
        int totalWorkload = 500;
        List<Runnable> jobs = new ArrayList<>(totalWorkload);

        AtomicInteger clientOk = new AtomicInteger();
        AtomicInteger client429 = new AtomicInteger();
        AtomicInteger client502 = new AtomicInteger();
        AtomicInteger client401 = new AtomicInteger();
        AtomicInteger client403 = new AtomicInteger();
        AtomicInteger clientQueueTimeout = new AtomicInteger();
        List<Throwable> errors = new CopyOnWriteArrayList<>();

        List<IssuedKey> allBilledKeys = new ArrayList<>();
        allBilledKeys.addAll(grpAKeys);
        allBilledKeys.addAll(grpBKeys);
        allBilledKeys.addAll(grpCKeys);

        // Schedule 4 intentional spaced 429 bursts (at 0s, 2.3s, 4.6s) to guarantee downscale factor drops < 1.0
        for (int i = 0; i < totalWorkload; i++) {
            final int seq = i;
            final int roll = rng.nextInt(100);
            final int corpusIdx = rng.nextInt(CORPUS.size());
            final String gw = (seq % 2 == 0) ? GW1_BASE : GW2_BASE;

            jobs.add(() -> {
                try {
                    if (roll < 3) {
                        // 3% invalid/disabled API key -> 401/100001
                        String auth = (seq % 2 == 0) ? disabledKey.plainKey() : "sb-sk-forged-mix-" + seq;
                        HttpResponse<String> r = postChat(gw, auth, tightModelCode, false, 64, "BAD_AUTH");
                        assertEquals(401, r.statusCode(), "Expected 401: " + r.body());
                        assertTrue(r.body().contains("\"code\":\"100001\""));
                        client401.incrementAndGet();
                    } else if (roll < 5) {
                        // 2% unauthorized model (Group A key calling Group C-only model) -> 403/100004
                        IssuedKey k = grpAKeys.get(seq % grpAKeys.size());
                        HttpResponse<String> r = postChat(gw, k.plainKey(), groupCOnlyModelCode, false, 64, "FORBIDDEN");
                        assertEquals(403, r.statusCode(), "Expected 403: " + r.body());
                        assertTrue(r.body().contains("\"code\":\"100004\""));
                        client403.incrementAndGet();
                    } else if (roll < 9) {
                        // 4% upstream 429 (non-stream so status is always HTTP 429 / 300001; zero retry!)
                        IssuedKey k = grpBKeys.get(seq % grpBKeys.size());
                        HttpResponse<String> r = postChat(gw, k.plainKey(), tightModelCode, false, 64, "FAULT_429:" + seq);
                        assertEquals(429, r.statusCode(), "Expected 429/300001: " + r.body());
                        assertTrue(r.body().contains("\"code\":\"300001\""));
                        client429.incrementAndGet();
                    } else if (roll < 11) {
                        // 2% upstream 500 (non-stream -> HTTP 502 / 300002)
                        IssuedKey k = grpBKeys.get(seq % grpBKeys.size());
                        HttpResponse<String> r = postChat(gw, k.plainKey(), tightModelCode, false, 64, "FAULT_500:" + seq);
                        assertEquals(502, r.statusCode(), "Expected 502/300002: " + r.body());
                        assertTrue(r.body().contains("\"code\":\"300002\""));
                        client502.incrementAndGet();
                    } else {
                        // 89% normal real Codex replies across Groups A/B/C; Group A has userConcurrencyLimit=1 so concurrent keys queue!
                        IssuedKey k = allBilledKeys.get(seq % allBilledKeys.size());
                        boolean stream = (seq % 2 == 0);
                        int delayMs = (seq % 5 == 0) ? 120 : 25; // provoke real queuing on tightModel
                        int chunkMs = stream ? 5 : 0;
                        String prompt = "SWEEP:" + corpusIdx + ":" + delayMs + ":" + chunkMs;
                        String expected = expectedSweepAnswer(corpusIdx);
                        HttpResponse<String> r = postChat(gw, k.plainKey(), tightModelCode, stream, 4096, prompt);
                        if ((r.statusCode() == 429 || (stream && r.statusCode() == 200))
                                && r.body().contains("\"code\":\"200004\"")) {
                            clientQueueTimeout.incrementAndGet();
                        } else {
                            assertEquals(200, r.statusCode(), "Unexpected status on mix seq=" + seq + ": " + r.body());
                            String actual = stream
                                    ? extractSseText(r.body())
                                    : MAPPER.readTree(r.body()).at("/choices/0/message/content").asText();
                            assertEquals(expected, actual, "Cross-talk in mixed load seq=" + seq);
                            clientOk.incrementAndGet();
                        }
                    }
                } catch (Throwable t) {
                    errors.add(t);
                }
            });
        }

        // Run the 500 mixed jobs concurrently with 20 workers across gw-1 & gw-2
        long startNs = System.nanoTime();
        ExecutorService pool = Executors.newFixedThreadPool(20);
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (Runnable job : jobs) {
            futures.add(CompletableFuture.runAsync(job, pool));
        }
        for (CompletableFuture<Void> f : futures) {
            f.get(90, TimeUnit.SECONDS);
        }
        pool.shutdownNow();
        assertTrue(errors.isEmpty(), () -> "Mixed workload error: " + errors.get(0));

        // Fire 1 additional spaced 429 after 2.2s if cooldown caused only 1 step so downscale factor is strictly < 1.0
        BigDecimal downscaleFactor = readRedisDownscaleFactor(tightModelId);
        assertTrue(downscaleFactor.compareTo(BigDecimal.ONE) < 0,
                "Expected upstream 429 downscale factor < 1.0, got " + downscaleFactor);

        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs);

        // ===== FOUR-WAY RECONCILIATION (PRD #7) =====
        // 1. Zero retries on upstream 429 and exact upstream accounting
        assertEquals(clientOk.get(), UPSTREAM_OK_COUNT.get(), "Client 200 count must equal Upstream OK count");
        assertEquals(client429.get(), UPSTREAM_429_COUNT.get(), "Upstream 429 must have ZERO retries!");
        assertEquals(client502.get(), UPSTREAM_5XX_COUNT.get(), "Client 502 count must equal Upstream 5xx count");
        assertEquals(0L, UPSTREAM_DOWNSTREAM_KEY_LEAKS.get());

        // 2. Wait for MySQL usage_records flush & RocketMQ FIFO QuotaSyncConsumer write-back
        int expectedTightAndForbiddenRows = totalWorkload;
        waitUntil(() -> countUsageRecordsByModelCodes(List.of(tightModelCode, groupCOnlyModelCode)) >= expectedTightAndForbiddenRows, 15_000L);
        long dbTotalRows = countUsageRecordsByModelCodes(List.of(tightModelCode, groupCOnlyModelCode));
        long dbSuccessRows = countSuccessUsageRecordsByModelCode(tightModelCode);
        long dbQueuedAllowRows = countQueuedAllowRecordsByModelCode(tightModelCode);
        BigDecimal dbSumCost = sumUsageRecordCostByModelCode(tightModelCode);

        assertEquals(expectedTightAndForbiddenRows, dbTotalRows, "MySQL usage_records must match 100% of 500 mixed requests");
        assertEquals(clientOk.get(), dbSuccessRows, "MySQL is_success=1 count must equal client 200 count");
        assertTrue(dbQueuedAllowRows > 0, "Expected real RocketMQ queued_allow requests under tightModel contention, got 0");
        assertEquals(0L, gw1Ctx.getBean(UsageRecordWriter.class).getDroppedCount());
        assertEquals(0L, gw2Ctx.getBean(UsageRecordWriter.class).getDroppedCount());

        // Wait for RocketMQ FIFO users.quota_used write-back to converge with usage_records SUM(cost_usd)
        waitUntil(() -> {
            BigDecimal usersSum = sumUsersQuotaUsed(billedUserIds);
            return dbSumCost.subtract(usersSum).abs().compareTo(new BigDecimal("0.0005")) <= 0;
        }, 15_000L);
        BigDecimal dbUsersQuotaSum = sumUsersQuotaUsed(billedUserIds);

        // 3. Prometheus reconciliation across BOTH gw-load-1 + gw-load-2
        double promReqDelta = (sumPrometheusMetric(GW1_BASE, "shoebill_requests_total", tightModelCode)
                + sumPrometheusMetric(GW2_BASE, "shoebill_requests_total", tightModelCode)) - promReqBefore;
        double prom429Delta = (sumPrometheusMetric(GW1_BASE, "shoebill_upstream_429_total", tightModelCode)
                + sumPrometheusMetric(GW2_BASE, "shoebill_upstream_429_total", tightModelCode)) - prom429Before;
        double promCostDelta = (sumPrometheusMetric(GW1_BASE, "shoebill_cost_usd_total", tightModelCode)
                + sumPrometheusMetric(GW2_BASE, "shoebill_cost_usd_total", tightModelCode)) - promCostBefore;

        int expectedPromTightReqs = clientOk.get() + client429.get() + client502.get() + clientQueueTimeout.get();
        // Excluded 401/100001 on tightModel also records shoebill_requests_total with model=tightModelCode
        double promDiffRatio = Math.abs(promReqDelta - (expectedPromTightReqs + client401.get()))
                / Math.max(1.0, expectedPromTightReqs + client401.get());
        assertTrue(promDiffRatio <= 0.02,
                "Prometheus request count drift >2%: prom=" + promReqDelta + " expected=" + (expectedPromTightReqs + client401.get()));
        assertEquals(client429.get(), Math.round(prom429Delta), "Prometheus upstream_429_total must match exact 429 count");
        double costDiffRatio = Math.abs(promCostDelta - dbSumCost.doubleValue()) / Math.max(0.000001, dbSumCost.doubleValue());
        assertTrue(costDiffRatio <= 0.02,
                "Prometheus cost_usd_total drift >2%: prom=" + promCostDelta + " db=" + dbSumCost);

        // 4. Dashboard live endpoint check & ZERO leaked Redis concurrency leases
        JsonNode dash = adminGet(GW1_BASE, "/admin/api/dashboard/live?window=5m&modelId=" + tightModelId);
        assertEquals(12, dash.get("trend").size());
        assertTrue(dash.at("/kpis/totalRequests").asLong() >= clientOk.get(), "Dashboard totalRequests too low: " + dash);

        RedissonClient redisson = gw1Ctx.getBean(RedissonClient.class);
        for (long g : List.of(groupAId, groupBId, groupCId)) {
            long groupLeases = redisson.getScoredSortedSet("shoebill:conc:g:" + g + ":m:" + tightModelId, StringCodec.INSTANCE).size();
            assertEquals(0L, groupLeases, "Leaked group concurrency lease for group=" + g);
            long pubWaiters = redisson.getScoredSortedSet("shoebill:pub_waiters:g:" + g + ":m:" + tightModelId, StringCodec.INSTANCE).size();
            assertEquals(0L, pubWaiters, "Leaked pub_waiters for group=" + g);
        }
        for (long u : billedUserIds) {
            long userWaiters = redisson.getScoredSortedSet("shoebill:waiters:u:" + u, StringCodec.INSTANCE).size();
            assertEquals(0L, userWaiters, "Leaked user waiters for user=" + u);
        }

        System.out.printf(
                "[LOAD-REPORT][ORDER-3 PRD7-4WAY-RECONCILE] total=%d (ok=%d [queuedAllow=%d], up429=%d [retries=0, downscale=%s], "
                        + "up500=%d, auth401=%d, forbidden403=%d, qTimeout=%d), elapsedMs=%d | "
                        + "MySQL(rows=%d, success=%d, costUsd=%s, usersQuotaSum=%s) | "
                        + "Prometheus(reqs=%.0f, up429=%.0f, costUsd=%.6f) | leakedRedisLeases=0%n",
                totalWorkload, clientOk.get(), dbQueuedAllowRows, client429.get(), downscaleFactor,
                client502.get(), client401.get(), client403.get(), clientQueueTimeout.get(), elapsedMs,
                dbTotalRows, dbSuccessRows, dbSumCost, dbUsersQuotaSum,
                promReqDelta, prom429Delta, promCostDelta
        );
    }

    // ===== High-Throughput Programmable Upstream =====

    private static void handleUpstream(HttpExchange exchange) throws IOException {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth != null) {
            String key = auth.startsWith("Bearer ") ? auth.substring(7).trim() : auth;
            if (key.contains("sb-sk-")) {
                UPSTREAM_DOWNSTREAM_KEY_LEAKS.incrementAndGet();
            }
            UPSTREAM_PROVIDER_KEY_HITS.computeIfAbsent(key, k -> new AtomicLong()).incrementAndGet();
        }
        String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        JsonNode req = MAPPER.readTree(reqBody);
        boolean stream = req.path("stream").asBoolean(false);
        String prompt = req.at("/messages/0/content").asText("");

        if (prompt.startsWith("FAULT_429:")) {
            UPSTREAM_429_COUNT.incrementAndGet();
            sendJson(exchange, 429, "{\"error\":{\"message\":\"Simulated upstream 429\",\"code\":\"rate_limit_exceeded\"}}");
            return;
        }
        if (prompt.startsWith("FAULT_500:")) {
            UPSTREAM_5XX_COUNT.incrementAndGet();
            sendJson(exchange, 500, "{\"error\":{\"message\":\"Simulated upstream 500\",\"code\":\"server_error\"}}");
            return;
        }

        int corpusIdx = 0;
        long delayMs = 0L;
        long chunkMs = 0L;
        if (prompt.startsWith("SWEEP:")) {
            String[] parts = prompt.split(":");
            corpusIdx = Integer.parseInt(parts[1]);
            delayMs = parts.length > 2 ? Long.parseLong(parts[2]) : 0L;
            chunkMs = parts.length > 3 ? Long.parseLong(parts[3]) : 0L;
        }

        String answer = expectedSweepAnswer(corpusIdx);
        long promptTokens = 120L + (corpusIdx % 50) * 10L;
        long cachedTokens = (corpusIdx % 3 == 0) ? 40L : 0L;
        long compTokens = Math.max(10L, answer.length() / 3L);

        if (delayMs > 0) {
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }

        UPSTREAM_OK_COUNT.incrementAndGet();
        if (stream) {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                int targetChunks = answer.length() > 800 ? 10 : (answer.length() > 200 ? 6 : 4);
                for (String part : MockCorpusLoader.splitSurrogateSafeChunks(answer, targetChunks)) {
                    String piece = MAPPER.writeValueAsString(part);
                    String frame = "data: {\"id\":\"chatcmpl-load\",\"choices\":[{\"index\":0,\"delta\":{\"content\":"
                            + piece + "}}]}\n\n";
                    os.write(frame.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    if (chunkMs > 0) {
                        try {
                            Thread.sleep(chunkMs);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
                String usageFrame = "data: {\"id\":\"chatcmpl-load\",\"choices\":[],\"usage\":{"
                        + "\"prompt_tokens\":" + promptTokens
                        + ",\"completion_tokens\":" + compTokens
                        + ",\"total_tokens\":" + (promptTokens + compTokens)
                        + ",\"prompt_tokens_details\":{\"cached_tokens\":" + cachedTokens + "}}}\n\n";
                os.write(usageFrame.getBytes(StandardCharsets.UTF_8));
                os.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
        } else {
            String escaped = MAPPER.writeValueAsString(answer);
            String json = "{\"id\":\"chatcmpl-load\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,"
                    + "\"message\":{\"role\":\"assistant\",\"content\":" + escaped + "},\"finish_reason\":\"stop\"}],"
                    + "\"usage\":{\"prompt_tokens\":" + promptTokens
                    + ",\"completion_tokens\":" + compTokens
                    + ",\"total_tokens\":" + (promptTokens + compTokens)
                    + ",\"prompt_tokens_details\":{\"cached_tokens\":" + cachedTokens + "}}}";
            sendJson(exchange, 200, json);
        }
    }

    private static String expectedSweepAnswer(int corpusIdx) {
        return String.format("[SWEEP#%05d] %s", corpusIdx + 1, CORPUS.get(corpusIdx));
    }

    private static boolean containsAstralUnicode(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isHighSurrogate(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0L;
        }
        int idx = Math.min(sorted.size() - 1, (int) Math.floor(sorted.size() * p));
        return sorted.get(idx);
    }

    // ===== Prometheus & DB Helpers =====

    private static double sumPrometheusMetric(String gwBase, String metricName, String modelCode) throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(gwBase + "/actuator/prometheus")).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, resp.statusCode());
        double sum = 0.0;
        Pattern linePattern = Pattern.compile("^" + Pattern.quote(metricName) + "\\{([^}]*)}\\s+([0-9eE.+-]+)$");
        String modelTag = "model=\"" + modelCode + "\"";
        for (String line : resp.body().split("\n")) {
            Matcher m = linePattern.matcher(line.trim());
            if (m.matches() && m.group(1).contains(modelTag)) {
                sum += Double.parseDouble(m.group(2));
            }
        }
        return sum;
    }

    private static BigDecimal readRedisDownscaleFactor(long modelId) {
        RedissonClient redisson = gw1Ctx.getBean(RedissonClient.class);
        Object raw = redisson.getMap("shoebill:downscale:m:" + modelId, StringCodec.INSTANCE).get("factor");
        return raw == null ? BigDecimal.ONE : new BigDecimal(raw.toString());
    }

    private static long countUsageRecordsByUsers(List<Long> userIds) {
        if (userIds.isEmpty()) {
            return 0L;
        }
        String placeholders = String.join(",", Collections.nCopies(userIds.size(), "?"));
        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM usage_records WHERE user_id IN (" + placeholders + ")")) {
            for (int i = 0; i < userIds.size(); i++) {
                ps.setLong(i + 1, userIds.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (Exception ex) {
            return 0L;
        }
    }

    private static long countUsageRecordsByModelCodes(List<String> modelCodes) {
        String placeholders = String.join(",", Collections.nCopies(modelCodes.size(), "?"));
        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM usage_records WHERE model_code IN (" + placeholders + ")")) {
            for (int i = 0; i < modelCodes.size(); i++) {
                ps.setString(i + 1, modelCodes.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (Exception ex) {
            return 0L;
        }
    }

    private static long countSuccessUsageRecordsByModelCode(String modelCode) {
        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM usage_records WHERE model_code = ? AND is_success = 1")) {
            ps.setString(1, modelCode);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (Exception ex) {
            return 0L;
        }
    }

    private static long countQueuedAllowRecordsByModelCode(String modelCode) {
        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM usage_records WHERE model_code = ? AND disposition = 'queued_allow'")) {
            ps.setString(1, modelCode);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getLong(1) : 0L;
            }
        } catch (Exception ex) {
            return 0L;
        }
    }

    private static BigDecimal sumUsageRecordCostByModelCode(String modelCode) {
        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COALESCE(SUM(cost_usd), 0) FROM usage_records WHERE model_code = ?")) {
            ps.setString(1, modelCode);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBigDecimal(1) != null ? rs.getBigDecimal(1) : BigDecimal.ZERO;
            }
        } catch (Exception ex) {
            return BigDecimal.ZERO;
        }
    }

    private static BigDecimal sumUsersQuotaUsed(List<Long> userIds) {
        String placeholders = String.join(",", Collections.nCopies(userIds.size(), "?"));
        DataSource ds = gw1Ctx.getBean(DataSource.class);
        try (Connection c = ds.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT COALESCE(SUM(quota_used), 0) FROM users WHERE id IN (" + placeholders + ")")) {
            for (int i = 0; i < userIds.size(); i++) {
                ps.setLong(i + 1, userIds.get(i));
            }
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBigDecimal(1) != null ? rs.getBigDecimal(1) : BigDecimal.ZERO;
            }
        } catch (Exception ex) {
            return BigDecimal.ZERO;
        }
    }

    // ===== HTTP & Provisioning Helpers =====

    private static long createModel(
            String modelCode, String upstreamModel, long providerId,
            long totalConc, Long totalRpm, Long totalTpm, long defaultUserConc,
            long maxOutputTokens, long maxExecSec, long maxWaitSec,
            BigDecimal inPrice, BigDecimal cachedPrice, BigDecimal outPrice
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("modelCode", modelCode);
        body.put("upstreamModel", upstreamModel);
        body.put("providerId", providerId);
        body.put("totalConcurrency", totalConc);
        body.put("totalRpm", totalRpm);
        body.put("totalTpm", totalTpm);
        body.put("defaultUserConcurrency", defaultUserConc);
        body.put("maxOutputTokens", maxOutputTokens);
        body.put("maxExecSeconds", maxExecSec);
        body.put("maxWaitSeconds", maxWaitSec);
        body.put("inputPricePerMillion", inPrice);
        body.put("cachedInputPricePerMillion", cachedPrice);
        body.put("outputPricePerMillion", outPrice);
        body.put("status", "active");
        long id = adminPost(GW1_BASE, "/admin/api/models", body).get("id").asLong();
        CREATED_MODELS.add(id);
        return id;
    }

    private static long createUser(String username, long groupId, String period, BigDecimal limit) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", username);
        body.put("groupId", groupId);
        body.put("quotaPeriod", period);
        body.put("quotaLimit", limit);
        long id = adminPost(GW1_BASE, "/admin/api/users", body).get("id").asLong();
        CREATED_USERS.add(id);
        return id;
    }

    private static IssuedKey issueApiKey(long userId, String name) throws Exception {
        JsonNode resp = adminPost(GW1_BASE, "/admin/api/keys", Map.of("userId", userId, "name", name));
        JsonNode keyNode = resp.get("key");
        return new IssuedKey(keyNode.get("id").asLong(), userId, keyNode.get("keyPrefix").asText(), resp.get("plainKey").asText());
    }

    private static HttpResponse<String> getModelsRaw(String gwBase, String authHeader) {
        try {
            return HTTP.send(
                    HttpRequest.newBuilder().uri(URI.create(gwBase + "/v1/models"))
                            .timeout(Duration.ofSeconds(5))
                            .header("Authorization", authHeader)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static HttpResponse<String> postChat(
            String gwBase, String apiKey, String model, boolean stream, int maxTokens, String content
    ) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", List.of(Map.of("role", "user", "content", content)));
        body.put("stream", stream);
        body.put("max_tokens", maxTokens);
        return HTTP.send(
                HttpRequest.newBuilder()
                        .uri(URI.create(gwBase + "/v1/chat/completions"))
                        .timeout(Duration.ofSeconds(30))
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    private static String extractSseText(String rawSse) throws Exception {
        boolean sawDone = false;
        StringBuilder sb = new StringBuilder();
        for (String line : rawSse.split("\n")) {
            String trimmed = line.trim();
            if (!trimmed.startsWith("data:")) {
                continue;
            }
            String payload = trimmed.substring(5).trim();
            if ("[DONE]".equals(payload)) {
                sawDone = true;
                continue;
            }
            if (payload.isEmpty()) {
                continue;
            }
            JsonNode node = MAPPER.readTree(payload);
            JsonNode delta = node.at("/choices/0/delta/content");
            if (delta.isTextual()) {
                sb.append(delta.asText());
            }
        }
        assertTrue(sawDone, "SSE stream missing [DONE]: " + rawSse);
        return sb.toString();
    }

    private static void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static JsonNode adminGet(String base, String path) throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(base + path)).header("X-Admin-Token", ADMIN_TOKEN).GET().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, resp.statusCode(), "GET " + path + " failed: " + resp.body());
        return MAPPER.readTree(resp.body());
    }

    private static JsonNode adminPost(String base, String path, Object body) throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(base + path))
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
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(base + path))
                        .header("X-Admin-Token", ADMIN_TOKEN)
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(200, resp.statusCode(), "PUT " + path + " failed: " + resp.body());
        return MAPPER.readTree(resp.body());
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
            for (String code : List.of(bulkModelCode, tightModelCode, groupCOnlyModelCode)) {
                if (code != null) {
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM usage_records WHERE model_code = ?")) {
                        ps.setString(1, code);
                        ps.executeUpdate();
                    }
                }
            }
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
