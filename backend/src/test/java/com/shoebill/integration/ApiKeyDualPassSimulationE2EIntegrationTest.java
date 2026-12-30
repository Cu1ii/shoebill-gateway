package com.shoebill.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.MockCorpusLoader;
import com.shoebill.ShoebillApplication;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLEncoder;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.api.RedissonClient;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * L3 full-stack dual-instance E2E simulation for BOTH API Key classes against real MySQL 8,
 * Redis 7, and RocketMQ 5.5 Proxy:
 *   1. Upstream Provider API Keys -> Mock Answer Dictionary: 6 fabricated upstream keys mapped
 *      directly by Authorization header on the programmable mock upstream, verifying Round-Robin,
 *      hot disable/delete via RTopic across gw-1 & gw-2, and zero downstream sb-sk-* leakage.
 *   2. User-side Gateway API Keys -> Mock Answer Production Simulation: 12+ real issued user keys
 *      across multiple groups/users with unique mock answers + latency/token profiles, verifying:
 *        - 30+ concurrent mixed streaming/non-streaming requests with 100% zero cross-talk
 *        - Full User×Key status matrix on BOTH /v1/chat/completions AND /v1/models
 *        - Cross-instance hot reload for Key disable -> 401, re-enable -> 200, soft-delete -> 401/404
 *        - Same-user multi-key shared concurrency queue + shared dollar quota + isolated audit records
 *        - User group switch and user disable propagating immediately to existing API keys
 *
 * Run with: mvn test -Dtest=ApiKeyDualPassSimulationE2EIntegrationTest -Dshoebill.it.enabled=true
 */
@EnabledIfSystemProperty(named = "shoebill.it.enabled", matches = "true")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ApiKeyDualPassSimulationE2EIntegrationTest {

    private static final int UPSTREAM_PORT = 18191;
    private static final int GW1_PORT = 18090;
    private static final int GW2_PORT = 18092;
    private static final String UPSTREAM_BASE = "http://127.0.0.1:" + UPSTREAM_PORT + "/v1";
    private static final String GW1_BASE = "http://127.0.0.1:" + GW1_PORT;
    private static final String GW2_BASE = "http://127.0.0.1:" + GW2_PORT;
    private static final String ADMIN_TOKEN = "keysim-admin-secret-token";
    private static final String INTERNAL_TOKEN = "keysim-internal-secret-token";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static final String RUN_TAG = "keysim_" + (System.currentTimeMillis() % 1_000_000L);
    private static final List<Long> CREATED_GROUPS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> CREATED_USERS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> CREATED_MODELS = Collections.synchronizedList(new ArrayList<>());
    private static final List<Long> CREATED_PROVIDERS = Collections.synchronizedList(new ArrayList<>());

    // Programmable mock-answer dictionaries on our embedded upstream server
    private static final Map<String, MockReplySpec> PROVIDER_KEY_MOCK_MAP = new ConcurrentHashMap<>();
    private static final Map<String, MockReplySpec> PROMPT_TAG_MOCK_MAP = new ConcurrentHashMap<>();
    private static final List<String> UPSTREAM_SEEN_AUTH_HEADERS = new CopyOnWriteArrayList<>();

    private static HttpServer mockUpstreamServer;
    private static ConfigurableApplicationContext gw1Ctx;
    private static ConfigurableApplicationContext gw2Ctx;

    private static long groupAId;
    private static long groupBId;
    private static long providerMapId;
    private static long providerUserSimId;
    private static long provMapModelId;
    private static String provMapModelCode;
    private static long userSimModelId;
    private static String userSimModelCode;
    private static long groupBOnlyModelId;
    private static String groupBOnlyModelCode;

    record MockReplySpec(
            String answerText,
            long firstByteDelayMs,
            long chunkDelayMs,
            long promptTokens,
            long cachedTokens,
            long completionTokens
    ) {}

    record IssuedKey(long keyId, String keyPrefix, String plainKey, String name) {}

    record UserSimScenario(
            long userId,
            IssuedKey issuedKey,
            String modelCode,
            String promptTag,
            String expectedAnswer,
            boolean stream
    ) {}

    @BeforeAll
    static void bootCluster() throws Exception {
        System.setProperty("spring.threads.virtual.enabled", "false");

        mockUpstreamServer = HttpServer.create(new InetSocketAddress("127.0.0.1", UPSTREAM_PORT), 0);
        mockUpstreamServer.setExecutor(Executors.newCachedThreadPool());
        mockUpstreamServer.createContext("/v1/chat/completions", ApiKeyDualPassSimulationE2EIntegrationTest::handleMockUpstream);
        mockUpstreamServer.start();

        gw1Ctx = new SpringApplicationBuilder(ShoebillApplication.class)
                .run(
                        "--server.port=" + GW1_PORT,
                        "--spring.threads.virtual.enabled=false",
                        "--spring.main.banner-mode=off",
                        "--spring.jmx.enabled=false",
                        "--shoebill.instance.id=gw-key-1",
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
                        "--shoebill.instance.id=gw-key-2",
                        "--shoebill.instance.ingress-url=" + GW2_BASE,
                        "--shoebill.security.admin-token=" + ADMIN_TOKEN,
                        "--shoebill.security.internal-token=" + INTERNAL_TOKEN,
                        "--shoebill.ratelimiter.queue-heartbeat-interval-seconds=1"
                );

        // Provision shared groups & providers
        groupAId = adminPost(GW1_BASE, "/admin/api/groups", Map.of(
                "name", RUN_TAG + "_grp_a",
                "defaultUserQueueLimit", 20
        )).get("id").asLong();
        CREATED_GROUPS.add(groupAId);

        groupBId = adminPost(GW1_BASE, "/admin/api/groups", Map.of(
                "name", RUN_TAG + "_grp_b",
                "defaultUserQueueLimit", 20
        )).get("id").asLong();
        CREATED_GROUPS.add(groupBId);

        providerMapId = adminPost(GW1_BASE, "/admin/api/providers", Map.of(
                "name", RUN_TAG + "_prov_keymap",
                "baseUrl", UPSTREAM_BASE,
                "supportsCancel", true
        )).get("id").asLong();
        CREATED_PROVIDERS.add(providerMapId);

        providerUserSimId = adminPost(GW1_BASE, "/admin/api/providers", Map.of(
                "name", RUN_TAG + "_prov_usersim",
                "baseUrl", UPSTREAM_BASE,
                "supportsCancel", true
        )).get("id").asLong();
        CREATED_PROVIDERS.add(providerUserSimId);
        adminPost(GW1_BASE, "/admin/api/providers/" + providerUserSimId + "/keys",
                Map.of("apiKey", "sk-e2e-usersim-upstream-01"));
        adminPost(GW1_BASE, "/admin/api/providers/" + providerUserSimId + "/keys",
                Map.of("apiKey", "sk-e2e-usersim-upstream-02"));

        int simKeyCount = MockCorpusLoader.resolveIntProp(MockCorpusLoader.KEY_COUNT_PROP, 10, 4, 200);
        long scaledConc = Math.max(30L, simKeyCount * 2L);
        long scaledRpm = Math.max(6000L, simKeyCount * 200L);
        long scaledTpm = Math.max(1_000_000L, simKeyCount * 50_000L);

        provMapModelCode = RUN_TAG + "-provmap";
        provMapModelId = createModel(provMapModelCode, "upstream-provmap", providerMapId,
                scaledConc, scaledRpm, scaledTpm, 10L, 4096L, 30L, 5L,
                new BigDecimal("1.0"), new BigDecimal("0.1"), new BigDecimal("2.0"));

        userSimModelCode = RUN_TAG + "-usersim";
        userSimModelId = createModel(userSimModelCode, "upstream-usersim", providerUserSimId,
                scaledConc, scaledRpm, scaledTpm, 1L, 4096L, 30L, 12L,
                new BigDecimal("3.0"), new BigDecimal("0.3"), new BigDecimal("15.0"));

        groupBOnlyModelCode = RUN_TAG + "-grpb-only";
        groupBOnlyModelId = createModel(groupBOnlyModelCode, "upstream-grpb", providerUserSimId,
                scaledConc, scaledRpm, scaledTpm, 5L, 4096L, 30L, 8L,
                new BigDecimal("1.0"), new BigDecimal("0.1"), new BigDecimal("2.0"));

        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", provMapModelId,
                "items", List.of(
                        Map.of("groupId", groupAId, "capacityPercent", 100, "userConcurrencyLimit", 10, "userQueueLimit", 20)
                )
        ));
        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", userSimModelId,
                "items", List.of(
                        Map.of("groupId", groupAId, "capacityPercent", 60, "userConcurrencyLimit", 1, "userQueueLimit", 10),
                        Map.of("groupId", groupBId, "capacityPercent", 40, "userConcurrencyLimit", 4, "userQueueLimit", 10)
                )
        ));
        adminPut(GW1_BASE, "/admin/api/group-models", Map.of(
                "modelId", groupBOnlyModelId,
                "items", List.of(
                        Map.of("groupId", groupBId, "capacityPercent", 100, "userConcurrencyLimit", 5, "userQueueLimit", 10)
                )
        ));
    }

    @AfterAll
    static void tearDownCluster() {
        try {
            cleanupDatabaseAndRedis();
        } catch (Exception ignored) {
        }
        closeQuietly(gw2Ctx);
        closeQuietly(gw1Ctx);
        if (mockUpstreamServer != null) {
            mockUpstreamServer.stop(0);
        }
    }

    @Test
    @Order(1)
    void upstreamProviderKeyToMockAnswerDictionaryRoundRobinZeroLeakageAndHotDisable() throws Exception {
        int providerKeyCount = MockCorpusLoader.resolveIntProp(MockCorpusLoader.PROVIDER_KEY_COUNT_PROP, 6, 4, 100);
        List<String> corpus = MockCorpusLoader.loadConfiguredCorpus().orElse(List.of());

        // 1. Register N fabricated upstream Provider Keys, each mapped directly to a unique mock answer
        List<Long> providerKeyIds = new ArrayList<>();
        List<String> providerKeys = new ArrayList<>();
        for (int i = 1; i <= providerKeyCount; i++) {
            String pKey = String.format("sk-e2e-provmap-key-%03d", i);
            providerKeys.add(pKey);
            String answer = corpus.isEmpty()
                    ? "[PROV_KEY_" + String.format("%02d", i) + "] 渠道伪回答-" + i + "|verified"
                    : String.format("[CORPUS_PROV#%03d] %s", i, corpus.get((i - 1) % corpus.size()));
            long compTok = corpus.isEmpty() ? (15L + i) : Math.max(10L, answer.length() / 3L);
            PROVIDER_KEY_MOCK_MAP.put(pKey, new MockReplySpec(answer, 10L, 4L, 40L + i, 10L, compTok));
            long pkId = adminPost(GW1_BASE, "/admin/api/providers/" + providerMapId + "/keys",
                    Map.of("apiKey", pKey)).get("id").asLong();
            providerKeyIds.add(pkId);
        }

        long callerId = createUser(RUN_TAG + "_prov_caller", groupAId, "5h", new BigDecimal("100.00"));
        IssuedKey callerKey = issueApiKey(callerId, "prov-caller-key");

        // Wait for RTopic propagation to gw-2
        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + callerKey.plainKey()).statusCode() == 200, 5000L);

        // 2. Send 2*N non-stream on gw-1 and N SSE stream on gw-2
        Map<String, Integer> gw1Answers = new HashMap<>();
        for (int i = 0; i < providerKeyCount * 2; i++) {
            HttpResponse<String> resp = postChat(GW1_BASE, callerKey.plainKey(), provMapModelCode,
                    false, 256, "prov-check-gw1-" + i);
            assertEquals(200, resp.statusCode(), "gw-1 failed: " + resp.body());
            String content = MAPPER.readTree(resp.body()).at("/choices/0/message/content").asText();
            gw1Answers.merge(content, 1, Integer::sum);
        }
        assertEquals(providerKeyCount, gw1Answers.size(),
                "All " + providerKeyCount + " upstream provider-key mock answers must appear on gw-1");
        for (String pk : providerKeys) {
            assertEquals(2, gw1Answers.getOrDefault(PROVIDER_KEY_MOCK_MAP.get(pk).answerText(), 0));
        }

        Map<String, Integer> gw2Answers = new HashMap<>();
        for (int i = 0; i < providerKeyCount; i++) {
            HttpResponse<String> resp = postChat(GW2_BASE, callerKey.plainKey(), provMapModelCode,
                    true, 256, "prov-check-gw2-" + i);
            assertEquals(200, resp.statusCode(), "gw-2 stream failed: " + resp.body());
            String content = extractSseText(resp.body());
            gw2Answers.merge(content, 1, Integer::sum);
        }
        assertEquals(providerKeyCount, gw2Answers.size(),
                "All " + providerKeyCount + " upstream provider-key mock answers must appear via SSE on gw-2");

        // 3. Hot-disable 2 provider keys (idx 1 & N-2) and delete 1 (idx N-1) on gw-1 -> must disappear on gw-2 via RTopic!
        int idxDis1 = 1;
        int idxDis2 = providerKeyCount - 2;
        int idxDel = providerKeyCount - 1;
        adminPut(GW1_BASE, "/admin/api/provider-keys/" + providerKeyIds.get(idxDis1), Map.of("status", "disabled"));
        adminPut(GW1_BASE, "/admin/api/provider-keys/" + providerKeyIds.get(idxDis2), Map.of("status", "disabled"));
        adminDelete(GW1_BASE, "/admin/api/provider-keys/" + providerKeyIds.get(idxDel));

        Set<String> retiredAnswers = Set.of(
                PROVIDER_KEY_MOCK_MAP.get(providerKeys.get(idxDis1)).answerText(),
                PROVIDER_KEY_MOCK_MAP.get(providerKeys.get(idxDis2)).answerText(),
                PROVIDER_KEY_MOCK_MAP.get(providerKeys.get(idxDel)).answerText()
        );
        Set<String> activeAnswers = new HashSet<>();
        for (int i = 0; i < providerKeyCount; i++) {
            if (i != idxDis1 && i != idxDis2 && i != idxDel) {
                activeAnswers.add(PROVIDER_KEY_MOCK_MAP.get(providerKeys.get(i)).answerText());
            }
        }
        int remainingCount = activeAnswers.size();

        // Wait until gw-2 snapshot reflects removed keys (2*remainingCount consecutive calls show zero retired answers)
        waitUntil(() -> {
            try {
                for (int i = 0; i < Math.min(8, remainingCount * 2); i++) {
                    HttpResponse<String> r = postChat(GW2_BASE, callerKey.plainKey(), provMapModelCode,
                            false, 128, "wait-hot-disable-" + i);
                    if (r.statusCode() != 200) {
                        return false;
                    }
                    String ans = MAPPER.readTree(r.body()).at("/choices/0/message/content").asText();
                    if (retiredAnswers.contains(ans)) {
                        return false;
                    }
                }
                return true;
            } catch (Exception ex) {
                return false;
            }
        }, 6000L);

        // Confirm 2*remainingCount deterministic calls on gw-2 hit ONLY the remaining active provider keys equally
        Map<String, Integer> afterDisable = new HashMap<>();
        for (int i = 0; i < remainingCount * 2; i++) {
            HttpResponse<String> r = postChat(GW2_BASE, callerKey.plainKey(), provMapModelCode,
                    false, 128, "after-disable-" + i);
            assertEquals(200, r.statusCode());
            String ans = MAPPER.readTree(r.body()).at("/choices/0/message/content").asText();
            assertFalse(retiredAnswers.contains(ans), "Retired provider key answer still served!");
            afterDisable.merge(ans, 1, Integer::sum);
        }
        assertEquals(activeAnswers, afterDisable.keySet());
        for (String ans : activeAnswers) {
            assertEquals(2, afterDisable.get(ans));
        }

        // Security invariant: downstream sb-sk-* user key MUST NEVER reach upstream
        assertTrue(UPSTREAM_SEEN_AUTH_HEADERS.stream().noneMatch(h -> h.contains("sb-sk-")),
                "Found downstream sb-sk-* key leaked to upstream!");
    }

    @Test
    @Order(2)
    void fabricatedMultiUserApiKeysProductionSimulationZeroCrossTalkAndAuthMatrix() throws Exception {
        int simKeyCount = MockCorpusLoader.resolveIntProp(MockCorpusLoader.KEY_COUNT_PROP, 10, 4, 200);
        List<String> corpus = MockCorpusLoader.loadConfiguredCorpus().orElse(List.of());

        // Provision real users & simKeyCount active gateway API keys (users 1 & 2 get 2 active keys each)
        List<UserSimScenario> validScenarios = new ArrayList<>();
        int userSeq = 0;
        int keySeq = 0;
        while (keySeq < simKeyCount) {
            userSeq++;
            boolean inGroupA = (userSeq % 3 != 0);
            long grp = inGroupA ? groupAId : groupBId;
            String modelCode = inGroupA ? userSimModelCode : groupBOnlyModelCode;
            long uid = createUser(RUN_TAG + "_sim_u" + userSeq, grp, "5h", new BigDecimal("100.00"));
            int keysForUser = (userSeq <= 2 && keySeq + 2 <= simKeyCount) ? 2 : 1;
            for (int k = 1; k <= keysForUser && keySeq < simKeyCount; k++) {
                keySeq++;
                IssuedKey issued = issueApiKey(uid, "sim-u" + userSeq + "-k" + k);
                String tag = RUN_TAG + "_PROMPT_K" + keySeq;
                boolean stream = (keySeq % 2 == 0);
                String expected = corpus.isEmpty()
                        ? "[USER_SIM_K" + keySeq + "] 独立伪回答|userId=" + uid
                                + "|keyId=" + issued.keyId() + "|stream=" + stream
                        : String.format("[CORPUS_USER#%04d|key=%d] %s",
                                keySeq, issued.keyId(), corpus.get((keySeq - 1) % corpus.size()));
                long compTok = corpus.isEmpty() ? (25L + k * 5L) : Math.max(10L, expected.length() / 3L);
                PROMPT_TAG_MOCK_MAP.put(tag, new MockReplySpec(
                        expected,
                        10L + (keySeq % 5) * 6L,
                        stream ? 4L : 0L,
                        100L + (keySeq % 20) * 10L,
                        (keySeq % 2 == 0) ? 30L : 0L,
                        compTok
                ));
                validScenarios.add(new UserSimScenario(uid, issued, modelCode, tag, expected, stream));
            }
        }

        // Negative auth matrix fixtures
        long uDisabledKeyOwner = createUser(RUN_TAG + "_u_dis_key", groupAId, "5h", new BigDecimal("10.00"));
        IssuedKey disabledKey = issueApiKey(uDisabledKeyOwner, "k-will-disable");
        adminPut(GW1_BASE, "/admin/api/keys/" + disabledKey.keyId(), Map.of("status", "disabled"));

        IssuedKey deletedKey = issueApiKey(uDisabledKeyOwner, "k-will-delete");
        adminDelete(GW1_BASE, "/admin/api/keys/" + deletedKey.keyId());

        long uDisabledUser = createUser(RUN_TAG + "_u_disabled", groupAId, "5h", new BigDecimal("10.00"));
        IssuedKey disabledUserKey = issueApiKey(uDisabledUser, "k-disabled-user");
        adminPut(GW1_BASE, "/admin/api/users/" + uDisabledUser, Map.of(
                "groupId", groupAId,
                "status", "disabled",
                "quotaPeriod", "5h",
                "quotaLimit", new BigDecimal("10.00"),
                "resetWindow", false
        ));

        // Wait for gw-2 RTopic reload of all created keys & status changes
        IssuedKey lastValid = validScenarios.get(validScenarios.size() - 1).issuedKey();
        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + lastValid.plainKey()).statusCode() == 200
                && getModelsRaw(GW2_BASE, "Bearer " + disabledUserKey.plainKey()).statusCode() == 401
                && getModelsRaw(GW2_BASE, "Bearer " + disabledKey.plainKey()).statusCode() == 401
                && getModelsRaw(GW2_BASE, "Bearer " + deletedKey.plainKey()).statusCode() == 401, 8000L);

        // Fire concurrent valid requests (2 rounds for <=20 keys, 1 round for larger scale) + 10 negative-auth probes
        int rounds = (simKeyCount <= 20) ? 2 : 1;
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(24, Math.max(16, simKeyCount)));
        CountDownLatch gate = new CountDownLatch(1);
        List<CompletableFuture<Void>> tasks = new ArrayList<>();
        try {
            for (int round = 0; round < rounds; round++) {
                final int r = round;
                for (UserSimScenario sc : validScenarios) {
                    String targetGw = ((r + sc.issuedKey().keyId()) % 2 == 0) ? GW1_BASE : GW2_BASE;
                    tasks.add(CompletableFuture.runAsync(() -> {
                        try {
                            gate.await(5, TimeUnit.SECONDS);
                            HttpResponse<String> resp = postChat(targetGw, sc.issuedKey().plainKey(),
                                    sc.modelCode(), sc.stream(), 256, sc.promptTag());
                            assertEquals(200, resp.statusCode(),
                                    "Valid user key failed on " + targetGw + ": " + resp.body());
                            String actual = sc.stream()
                                    ? extractSseText(resp.body())
                                    : MAPPER.readTree(resp.body()).at("/choices/0/message/content").asText();
                            assertEquals(sc.expectedAnswer(), actual,
                                    "Cross-talk detected for " + sc.promptTag() + " on " + targetGw);
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }, pool));
                }
            }

            List<String> rejectedAuthHeaders = List.of(
                    "Bearer " + disabledKey.plainKey(),
                    "Bearer " + deletedKey.plainKey(),
                    "Bearer " + disabledUserKey.plainKey(),
                    "Bearer sb-sk-forged-e2e-does-not-exist",
                    "Basic Zm9vOmJhcg=="
            );
            for (String badAuth : rejectedAuthHeaders) {
                for (String targetGw : List.of(GW1_BASE, GW2_BASE)) {
                    tasks.add(CompletableFuture.runAsync(() -> {
                        try {
                            gate.await(5, TimeUnit.SECONDS);
                            HttpResponse<String> mResp = getModelsRaw(targetGw, badAuth);
                            assertEquals(401, mResp.statusCode(),
                                    "/v1/models must reject " + badAuth + " on " + targetGw + ": " + mResp.body());
                            assertTrue(mResp.body().contains("\"code\":\"100001\""));
                            assertEquals("Bearer", mResp.headers().firstValue("WWW-Authenticate").orElse(""));

                            HttpResponse<String> cResp = postChatRawAuth(targetGw, badAuth, userSimModelCode, "bad");
                            assertEquals(401, cResp.statusCode(),
                                    "/v1/chat/completions must reject " + badAuth + " on " + targetGw + ": " + cResp.body());
                            assertTrue(cResp.body().contains("\"code\":\"100001\""));
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }, pool));
                }
            }

            gate.countDown();
            long waitSec = Math.max(30L, simKeyCount * 2L);
            for (CompletableFuture<Void> t : tasks) {
                t.get(waitSec, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        // Confirm zero user sb-sk-* keys leaked upstream during concurrent simulation
        assertTrue(UPSTREAM_SEEN_AUTH_HEADERS.stream().noneMatch(h -> h.contains("sb-sk-")));
    }

    @Test
    @Order(3)
    void userApiKeyLifecycleHotReloadDisableReenableAndDeleteAcrossInstances() throws Exception {
        long uid = createUser(RUN_TAG + "_u_lifecycle", groupAId, "5h", new BigDecimal("10.00"));
        IssuedKey key = issueApiKey(uid, "k-lifecycle");
        String tag = RUN_TAG + "_LIFECYCLE_TAG";
        String expected = "[LIFECYCLE_OK] keyId=" + key.keyId();
        PROMPT_TAG_MOCK_MAP.put(tag, new MockReplySpec(expected, 10L, 0L, 30L, 0L, 10L));

        // 1. Newly issued on gw-1 -> immediately active on gw-2
        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + key.plainKey()).statusCode() == 200, 5000L);
        HttpResponse<String> ok1 = postChat(GW2_BASE, key.plainKey(), userSimModelCode, false, 32, tag);
        assertEquals(200, ok1.statusCode());
        assertEquals(expected, MAPPER.readTree(ok1.body()).at("/choices/0/message/content").asText());

        // 2. Disable on gw-1 -> gw-2 rejects both /v1/models and /v1/chat/completions with 401/100001
        adminPut(GW1_BASE, "/admin/api/keys/" + key.keyId(), Map.of("status", "disabled"));
        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + key.plainKey()).statusCode() == 401, 5000L);
        HttpResponse<String> disChat = postChat(GW2_BASE, key.plainKey(), userSimModelCode, false, 32, tag);
        assertEquals(401, disChat.statusCode());
        assertTrue(disChat.body().contains("\"code\":\"100001\""));

        // 3. Re-enable on gw-1 -> gw-2 resumes 200 with exact mock answer
        adminPut(GW1_BASE, "/admin/api/keys/" + key.keyId(), Map.of("status", "active"));
        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + key.plainKey()).statusCode() == 200, 5000L);
        HttpResponse<String> ok2 = postChat(GW2_BASE, key.plainKey(), userSimModelCode, false, 32, tag);
        assertEquals(200, ok2.statusCode());
        assertEquals(expected, MAPPER.readTree(ok2.body()).at("/choices/0/message/content").asText());

        // 4. Soft-delete on gw-1 -> permanently 401 on gw-2, hidden in /admin/api/users, PUT returns 404/400004
        adminDelete(GW1_BASE, "/admin/api/keys/" + key.keyId());
        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + key.plainKey()).statusCode() == 401, 5000L);
        assertEquals(401, postChat(GW2_BASE, key.plainKey(), userSimModelCode, false, 32, tag).statusCode());

        HttpResponse<String> reviveDeleted = adminPutRaw(GW1_BASE, "/admin/api/keys/" + key.keyId(), Map.of("status", "active"));
        assertEquals(404, reviveDeleted.statusCode());
        assertTrue(reviveDeleted.body().contains("\"code\":\"400004\""));

        JsonNode users = adminGet(GW1_BASE, "/admin/api/users");
        for (JsonNode u : users) {
            if (u.get("id").asLong() == uid) {
                assertEquals(0, u.get("keys").size(), "Soft-deleted key must not appear in /admin/api/users");
            }
        }
    }

    @Test
    @Order(4)
    void sameUserMultiKeySharesConcurrencyQueueAndQuotaWhileAuditingSeparately() throws Exception {
        // 1. Same user holds key1 & key2 on userSimModel (Group A userConcurrencyLimit = 1)
        long multiUid = createUser(RUN_TAG + "_u_multikey", groupAId, "5h", new BigDecimal("20.00"));
        IssuedKey key1 = issueApiKey(multiUid, "mk-alpha");
        IssuedKey key2 = issueApiKey(multiUid, "mk-beta");

        String tag1 = RUN_TAG + "_MK_SLOW_1";
        String tag2 = RUN_TAG + "_MK_QUEUED_2";
        String ans1 = "[MK_ALPHA_SLOW] from-key1-" + key1.keyId();
        String ans2 = "[MK_BETA_QUEUED] from-key2-" + key2.keyId();
        PROMPT_TAG_MOCK_MAP.put(tag1, new MockReplySpec(ans1, 1300L, 0L, 60L, 0L, 20L));
        PROMPT_TAG_MOCK_MAP.put(tag2, new MockReplySpec(ans2, 50L, 10L, 80L, 20L, 30L));

        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + key2.plainKey()).statusCode() == 200, 5000L);

        // Fire slow key1 on gw-1, wait 300ms so slot is occupied, then fire key2 (SSE) on gw-2 -> must queue & succeed!
        CompletableFuture<HttpResponse<String>> f1 = CompletableFuture.supplyAsync(() ->
                postChatUnchecked(GW1_BASE, key1.plainKey(), userSimModelCode, false, 64, tag1));
        Thread.sleep(300L);
        CompletableFuture<HttpResponse<String>> f2 = CompletableFuture.supplyAsync(() ->
                postChatUnchecked(GW2_BASE, key2.plainKey(), userSimModelCode, true, 64, tag2));

        HttpResponse<String> r1 = f1.get(15, TimeUnit.SECONDS);
        HttpResponse<String> r2 = f2.get(15, TimeUnit.SECONDS);
        assertEquals(200, r1.statusCode(), "key1 failed: " + r1.body());
        assertEquals(200, r2.statusCode(), "key2 queued stream failed: " + r2.body());
        assertEquals(ans1, MAPPER.readTree(r1.body()).at("/choices/0/message/content").asText());
        assertEquals(ans2, extractSseText(r2.body()));

        // Wait for UsageRecordWriter flush and verify:
        // - key2 went through queued_allow (proving multi-key shares userConcurrencyLimit=1!)
        // - /admin/api/records?apiKeyId=... strictly isolates key1 vs key2 records
        waitUntil(() -> countUsageRecordsByUser(multiUid) >= 2, 5000L);

        JsonNode recKey1 = adminGet(GW1_BASE, "/admin/api/records?apiKeyId=" + key1.keyId());
        assertEquals(1, recKey1.get("total").asLong());
        assertEquals(key1.keyId(), recKey1.at("/items/0/apiKeyId").asLong());
        assertEquals("direct_allow", recKey1.at("/items/0/disposition").asText());

        JsonNode recKey2 = adminGet(GW1_BASE, "/admin/api/records?apiKeyId=" + key2.keyId());
        assertEquals(1, recKey2.get("total").asLong());
        assertEquals(key2.keyId(), recKey2.at("/items/0/apiKeyId").asLong());
        assertEquals("queued_allow", recKey2.at("/items/0/disposition").asText(),
                "Second key of same user must hit personal queue when userConcurrencyLimit=1");

        // Soft-delete key2 -> historical records query by apiKeyId & search by name/prefix must still resolve keyPrefix!
        adminDelete(GW1_BASE, "/admin/api/keys/" + key2.keyId());
        JsonNode recAfterDelete = adminGet(GW1_BASE,
                "/admin/api/records?apiKeyId=" + key2.keyId()
                        + "&search=" + URLEncoder.encode("mk-beta", StandardCharsets.UTF_8));
        assertEquals(1, recAfterDelete.get("total").asLong());
        assertEquals(key2.keyPrefix(), recAfterDelete.at("/items/0/keyPrefix").asText());

        // 2. Shared dollar quota across two keys of the same user
        long lowUid = createUser(RUN_TAG + "_u_mk_quota", groupAId, "5h", new BigDecimal("0.000001"));
        IssuedKey qKey1 = issueApiKey(lowUid, "q-key-1");
        IssuedKey qKey2 = issueApiKey(lowUid, "q-key-2");
        String qTag = RUN_TAG + "_MK_QUOTA_BURN";
        PROMPT_TAG_MOCK_MAP.put(qTag, new MockReplySpec("[BURN_QUOTA_OK]", 10L, 0L, 500L, 0L, 200L));

        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + qKey2.plainKey()).statusCode() == 200, 5000L);

        HttpResponse<String> burn = postChat(GW1_BASE, qKey1.plainKey(), userSimModelCode, false, 64, qTag);
        assertEquals(200, burn.statusCode());

        // qKey2 on gw-2 must immediately hit 403 / 100005 because quota is shared per userId
        HttpResponse<String> blockedByQuota = postChat(GW2_BASE, qKey2.plainKey(), userSimModelCode, false, 64, qTag);
        assertEquals(403, blockedByQuota.statusCode(), "Second key must share user quota: " + blockedByQuota.body());
        assertTrue(blockedByQuota.body().contains("\"code\":\"100005\""));
        assertTrue(blockedByQuota.body().contains("remaining_quota_usd"));
    }

    @Test
    @Order(5)
    void userGroupSwitchAndUserDisablePropagateToExistingKeyAcrossInstances() throws Exception {
        long uid = createUser(RUN_TAG + "_u_switch", groupAId, "5h", new BigDecimal("10.00"));
        IssuedKey key = issueApiKey(uid, "k-switch");
        String tagB = RUN_TAG + "_GROUP_B_ONLY";
        String expectedB = "[GROUP_B_MODEL_OK] user=" + uid;
        PROMPT_TAG_MOCK_MAP.put(tagB, new MockReplySpec(expectedB, 10L, 0L, 20L, 0L, 10L));

        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + key.plainKey()).statusCode() == 200, 5000L);

        // Initially in Group A -> Group B-only model is 403 / 100004
        HttpResponse<String> forbiddenBefore = postChat(GW2_BASE, key.plainKey(), groupBOnlyModelCode, false, 32, tagB);
        assertEquals(403, forbiddenBefore.statusCode());
        assertTrue(forbiddenBefore.body().contains("\"code\":\"100004\""));

        // Move user to Group B on gw-1 without changing the API key
        adminPut(GW1_BASE, "/admin/api/users/" + uid, Map.of(
                "groupId", groupBId,
                "status", "active",
                "quotaPeriod", "5h",
                "quotaLimit", new BigDecimal("10.00"),
                "resetWindow", false
        ));

        // Same key on gw-2 now sees groupBOnlyModelCode in /v1/models, gets 403 on provMapModelCode (Group A only), 200 on groupBOnlyModelCode
        waitUntil(() -> {
            HttpResponse<String> m = getModelsRaw(GW2_BASE, "Bearer " + key.plainKey());
            return m.statusCode() == 200
                    && m.body().contains(groupBOnlyModelCode)
                    && !m.body().contains(provMapModelCode);
        }, 5000L);

        HttpResponse<String> groupAForbiddenNow = postChat(GW2_BASE, key.plainKey(), provMapModelCode, false, 32, tagB);
        assertEquals(403, groupAForbiddenNow.statusCode());
        assertTrue(groupAForbiddenNow.body().contains("\"code\":\"100004\""));

        HttpResponse<String> groupBAllowedNow = postChat(GW2_BASE, key.plainKey(), groupBOnlyModelCode, false, 32, tagB);
        assertEquals(200, groupBAllowedNow.statusCode(), groupBAllowedNow.body());
        assertEquals(expectedB, MAPPER.readTree(groupBAllowedNow.body()).at("/choices/0/message/content").asText());

        // Disable user on gw-1 -> same existing key must immediately get 401/100001 on BOTH /v1/models and /v1/chat/completions on gw-2
        adminPut(GW1_BASE, "/admin/api/users/" + uid, Map.of(
                "groupId", groupBId,
                "status", "disabled",
                "quotaPeriod", "5h",
                "quotaLimit", new BigDecimal("10.00"),
                "resetWindow", false
        ));
        waitUntil(() -> getModelsRaw(GW2_BASE, "Bearer " + key.plainKey()).statusCode() == 401, 5000L);
        HttpResponse<String> modelsAfterDisable = getModelsRaw(GW2_BASE, "Bearer " + key.plainKey());
        assertEquals(401, modelsAfterDisable.statusCode());
        assertTrue(modelsAfterDisable.body().contains("\"code\":\"100001\""));

        HttpResponse<String> chatAfterDisable = postChat(GW2_BASE, key.plainKey(), groupBOnlyModelCode, false, 32, tagB);
        assertEquals(401, chatAfterDisable.statusCode());
        assertTrue(chatAfterDisable.body().contains("\"code\":\"100001\""));
    }

    // ===== Programmable Mock Upstream Handler =====

    private static void handleMockUpstream(HttpExchange exchange) throws IOException {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        if (auth != null) {
            UPSTREAM_SEEN_AUTH_HEADERS.add(auth);
        }
        String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        JsonNode req = MAPPER.readTree(reqBody);
        boolean stream = req.path("stream").asBoolean(false);
        String prompt = req.at("/messages/0/content").asText("");
        String receivedKey = (auth != null && auth.startsWith("Bearer ")) ? auth.substring(7).trim() : "";

        // Priority 1: explicit promptTag -> mock answer (for user-key anti-cross-talk simulation)
        // Priority 2: upstream providerKey -> mock answer (for provider-key dictionary simulation)
        MockReplySpec spec = PROMPT_TAG_MOCK_MAP.get(prompt);
        if (spec == null) {
            spec = PROVIDER_KEY_MOCK_MAP.get(receivedKey);
        }
        if (spec == null) {
            spec = new MockReplySpec("DEFAULT_MOCK_REPLY", 5L, 0L, 10L, 0L, 5L);
        }

        if (spec.firstByteDelayMs() > 0) {
            try {
                Thread.sleep(spec.firstByteDelayMs());
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }

        if (stream) {
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream os = exchange.getResponseBody()) {
                String text = spec.answerText();
                int targetChunks = text.length() > 300 ? 8 : 4;
                for (String part : MockCorpusLoader.splitSurrogateSafeChunks(text, targetChunks)) {
                    String piece = MAPPER.writeValueAsString(part);
                    String frame = "data: {\"id\":\"chatcmpl-keysim\",\"choices\":[{\"index\":0,\"delta\":{\"content\":"
                            + piece + "}}]}\n\n";
                    os.write(frame.getBytes(StandardCharsets.UTF_8));
                    os.flush();
                    if (spec.chunkDelayMs() > 0) {
                        try {
                            Thread.sleep(spec.chunkDelayMs());
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }
                String usageFrame = "data: {\"id\":\"chatcmpl-keysim\",\"choices\":[],\"usage\":{"
                        + "\"prompt_tokens\":" + spec.promptTokens()
                        + ",\"completion_tokens\":" + spec.completionTokens()
                        + ",\"total_tokens\":" + (spec.promptTokens() + spec.completionTokens())
                        + ",\"prompt_tokens_details\":{\"cached_tokens\":" + spec.cachedTokens() + "}}}\n\n";
                os.write(usageFrame.getBytes(StandardCharsets.UTF_8));
                os.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
                os.flush();
            }
        } else {
            String escaped = MAPPER.writeValueAsString(spec.answerText());
            String json = "{\"id\":\"chatcmpl-keysim\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,"
                    + "\"message\":{\"role\":\"assistant\",\"content\":" + escaped + "},\"finish_reason\":\"stop\"}],"
                    + "\"usage\":{\"prompt_tokens\":" + spec.promptTokens()
                    + ",\"completion_tokens\":" + spec.completionTokens()
                    + ",\"total_tokens\":" + (spec.promptTokens() + spec.completionTokens())
                    + ",\"prompt_tokens_details\":{\"cached_tokens\":" + spec.cachedTokens() + "}}}";
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
            exchange.sendResponseHeaders(200, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        }
    }

    // ===== Helpers =====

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
        long id = adminPost(GW1_BASE, "/admin/api/users", Map.of(
                "username", username,
                "groupId", groupId,
                "quotaPeriod", period,
                "quotaLimit", limit
        )).get("id").asLong();
        CREATED_USERS.add(id);
        return id;
    }

    private static IssuedKey issueApiKey(long userId, String name) throws Exception {
        JsonNode resp = adminPost(GW1_BASE, "/admin/api/keys", Map.of("userId", userId, "name", name));
        JsonNode keyNode = resp.get("key");
        return new IssuedKey(
                keyNode.get("id").asLong(),
                keyNode.get("keyPrefix").asText(),
                resp.get("plainKey").asText(),
                name
        );
    }

    private static HttpResponse<String> getModelsRaw(String gwBase, String authHeader) {
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(gwBase + "/v1/models"))
                    .timeout(Duration.ofSeconds(5))
                    .GET();
            if (authHeader != null) {
                b.header("Authorization", authHeader);
            }
            return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }

    private static HttpResponse<String> postChatUnchecked(
            String gwBase, String apiKey, String model, boolean stream, int maxTokens, String content
    ) {
        try {
            return postChat(gwBase, apiKey, model, stream, maxTokens, content);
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
                        .timeout(Duration.ofSeconds(15))
                        .header("Authorization", "Bearer " + apiKey)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    private static HttpResponse<String> postChatRawAuth(
            String gwBase, String rawAuthHeader, String model, String content
    ) throws Exception {
        Map<String, Object> body = Map.of(
                "model", model,
                "messages", List.of(Map.of("role", "user", "content", content)),
                "stream", false
        );
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(gwBase + "/v1/chat/completions"))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)));
        if (rawAuthHeader != null) {
            b.header("Authorization", rawAuthHeader);
        }
        return HTTP.send(b.build(), HttpResponse.BodyHandlers.ofString());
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

    private static JsonNode adminGet(String base, String path) throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(base + path))
                        .header("X-Admin-Token", ADMIN_TOKEN).GET().build(),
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
        HttpResponse<String> resp = adminPutRaw(base, path, body);
        assertEquals(200, resp.statusCode(), "PUT " + path + " failed: " + resp.body());
        return MAPPER.readTree(resp.body());
    }

    private static HttpResponse<String> adminPutRaw(String base, String path, Object body) throws Exception {
        return HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(base + path))
                        .header("X-Admin-Token", ADMIN_TOKEN)
                        .header("Content-Type", "application/json")
                        .PUT(HttpRequest.BodyPublishers.ofString(MAPPER.writeValueAsString(body)))
                        .build(),
                HttpResponse.BodyHandlers.ofString()
        );
    }

    private static void adminDelete(String base, String path) throws Exception {
        HttpResponse<String> resp = HTTP.send(
                HttpRequest.newBuilder().uri(URI.create(base + path))
                        .header("X-Admin-Token", ADMIN_TOKEN)
                        .DELETE().build(),
                HttpResponse.BodyHandlers.ofString()
        );
        assertEquals(204, resp.statusCode(), "DELETE " + path + " failed: " + resp.body());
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
            deleteByIds(c, "DELETE FROM usage_records WHERE model_code = ?", List.of());
            deleteByIds(c, "DELETE FROM api_keys WHERE user_id = ?", CREATED_USERS);
            deleteByIds(c, "DELETE FROM users WHERE id = ?", CREATED_USERS);
            deleteByIds(c, "DELETE FROM group_models WHERE model_id = ?", CREATED_MODELS);
            deleteByIds(c, "DELETE FROM group_models WHERE group_id = ?", CREATED_GROUPS);
            deleteByIds(c, "DELETE FROM models WHERE id = ?", CREATED_MODELS);
            deleteByIds(c, "DELETE FROM provider_keys WHERE provider_id = ?", CREATED_PROVIDERS);
            deleteByIds(c, "DELETE FROM providers WHERE id = ?", CREATED_PROVIDERS);
            deleteByIds(c, "DELETE FROM user_groups WHERE id = ?", CREATED_GROUPS);
            // Also clean excluded invalid_api_key rows created by forged/malformed auth probes for our RUN_TAG model codes
            for (String code : List.of(provMapModelCode, userSimModelCode, groupBOnlyModelCode)) {
                if (code != null) {
                    try (PreparedStatement ps = c.prepareStatement("DELETE FROM usage_records WHERE model_code = ?")) {
                        ps.setString(1, code);
                        ps.executeUpdate();
                    }
                }
            }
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
