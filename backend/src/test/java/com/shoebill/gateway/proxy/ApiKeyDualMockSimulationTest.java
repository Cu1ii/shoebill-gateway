package com.shoebill.gateway.proxy;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.MockCorpusLoader;
import com.shoebill.TestFixtures;
import com.shoebill.gateway.admin.AdminDtos.CreateKeyReq;
import com.shoebill.gateway.admin.AdminDtos.CreateKeyResp;
import com.shoebill.gateway.admin.AdminDtos.StatusUpdateReq;
import com.shoebill.gateway.admin.AdminRequestValidator;
import com.shoebill.gateway.admin.AdminService;
import com.shoebill.gateway.config.GatewayErrorCodes;
import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.snapshot.DataInitializer;
import com.shoebill.gateway.web.BizException;
import com.shoebill.gateway.mapper.ApiKeyMapper;
import com.shoebill.gateway.mapper.GatewaySettingMapper;
import com.shoebill.gateway.mapper.GroupModelMapper;
import com.shoebill.gateway.mapper.ModelMapper;
import com.shoebill.gateway.mapper.ProviderKeyMapper;
import com.shoebill.gateway.mapper.ProviderMapper;
import com.shoebill.gateway.mapper.UsageRecordMapper;
import com.shoebill.gateway.mapper.UserGroupMapper;
import com.shoebill.gateway.mapper.UserMapper;
import com.shoebill.gateway.mapper.entity.ApiKeyRow;
import com.shoebill.gateway.mapper.entity.GatewaySettingRow;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import com.shoebill.gateway.mapper.entity.UserGroupRow;
import com.shoebill.gateway.mapper.entity.UserRow;
import com.shoebill.gateway.quota.QuotaSyncProducer;
import com.shoebill.gateway.records.UsageRecordWriter;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.KeyIdentity;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.UserIdentity;
import com.shoebill.gateway.web.GlobalExceptionAdvice;
import com.shoebill.ratelimiter.AcquireCommand;
import com.shoebill.ratelimiter.AcquireDecision;
import com.shoebill.ratelimiter.CancelResult;
import com.shoebill.ratelimiter.LeaseHandle;
import com.shoebill.ratelimiter.QuotaCommand;
import com.shoebill.ratelimiter.QuotaResult;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.ratelimiter.ServiceQpsGuard;
import com.shoebill.reporter.ReporterModuleFactory;
import com.shoebill.reporter.ShoebillReporter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * L1 dedicated tests for BOTH classes of API Keys:
 *   1. User-side Gateway API Keys (sb-sk-...): Header parsing boundaries, User×Key status matrix
 *      across /v1/chat/completions & /v1/models, AdminService key lifecycle state machine,
 *      ConfigSnapshotStore exclusion of disabled/deleted keys, and 16 fabricated user API keys
 *      mapped to unique mock answers verified under concurrency for zero cross-talk & exact audit.
 *   2. Upstream Provider API Keys (sk-prov-...): 6 fabricated upstream keys mapped directly by
 *      received Authorization header to unique mock answers, verifying exact Round-Robin rotation,
 *      zero downstream sb-sk-... key leakage to upstream, and hot removal of disabled keys.
 */
class ApiKeyDualMockSimulationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer upstreamServer;
    private String upstreamBaseUrl;
    private final AtomicReference<UpstreamHandler> upstreamHandler = new AtomicReference<>();
    private final List<String> seenUpstreamAuthHeaders = new CopyOnWriteArrayList<>();

    private SimpleMeterRegistry meterRegistry;
    private ShoebillReporter reporter;
    private ConfigSnapshotStore snapshotStore;
    private PendingRequestRegistry pendingRequestRegistry;
    private AllowAllRateLimiterFacade fakeLimiter;
    private List<UsageRecordRow> recordedUsageRows;
    private UsageRecordWriter usageRecordWriter;
    private QuotaSyncProducer quotaSyncProducer;
    private ExecutorService admissionExecutor;
    private ExecutorService upstreamIoExecutor;
    private ExecutorService streamWriterExecutor;
    private ExecutorService quotaSyncExecutor;
    private ScheduledExecutorService scheduler;
    private HttpClient httpClient;

    @FunctionalInterface
    interface UpstreamHandler {
        void handle(HttpExchange exchange, String authHeader, String requestBody) throws IOException;
    }

    record UserKeyProfile(
            long userId,
            long apiKeyId,
            String plainKey,
            String promptTag,
            String expectedAnswer,
            boolean stream,
            long firstByteDelayMs,
            long chunkDelayMs,
            long promptTokens,
            long cachedTokens,
            long completionTokens
    ) {}

    @BeforeEach
    void setUp() throws Exception {
        seenUpstreamAuthHeaders.clear();
        upstreamServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstreamServer.setExecutor(Executors.newCachedThreadPool());
        upstreamServer.createContext("/v1/chat/completions", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth != null) {
                seenUpstreamAuthHeaders.add(auth);
            }
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            UpstreamHandler handler = upstreamHandler.get();
            if (handler == null) {
                sendJson(exchange, 500, "{\"error\":{\"message\":\"no handler\"}}");
                return;
            }
            handler.handle(exchange, auth, reqBody);
        });
        upstreamServer.start();
        upstreamBaseUrl = "http://127.0.0.1:" + upstreamServer.getAddress().getPort() + "/v1";

        meterRegistry = new SimpleMeterRegistry();
        reporter = ReporterModuleFactory.create(meterRegistry, "gw-key-l1");
        snapshotStore = mock(ConfigSnapshotStore.class);
        pendingRequestRegistry = new PendingRequestRegistry();
        fakeLimiter = new AllowAllRateLimiterFacade();

        recordedUsageRows = new CopyOnWriteArrayList<>();
        usageRecordWriter = new UsageRecordWriter(null, TestFixtures.defaultProperties()) {
            @Override
            public boolean enqueue(UsageRecordRow row) {
                recordedUsageRows.add(row);
                return true;
            }
        };
        quotaSyncProducer = new QuotaSyncProducer(fakeLimiter, objectMapper) {
            @Override
            public void enqueueUserQuotaSync(long userId, long windowStartMs, BigDecimal quotaUsedUsd) {
                // no-op for hermetic L1
            }
        };

        admissionExecutor = Executors.newFixedThreadPool(16);
        upstreamIoExecutor = Executors.newFixedThreadPool(16);
        streamWriterExecutor = Executors.newFixedThreadPool(16);
        quotaSyncExecutor = Executors.newFixedThreadPool(4);
        scheduler = Executors.newScheduledThreadPool(4);
        httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .executor(upstreamIoExecutor)
                .build();
    }

    @AfterEach
    void tearDown() {
        upstreamServer.stop(0);
        admissionExecutor.shutdownNow();
        upstreamIoExecutor.shutdownNow();
        streamWriterExecutor.shutdownNow();
        quotaSyncExecutor.shutdownNow();
        scheduler.shutdownNow();
    }

    private ChatAdmissionService createAdmissionService() {
        ShoebillProperties props = TestFixtures.defaultProperties();
        return new ChatAdmissionService(
                snapshotStore,
                fakeLimiter,
                new TokenEstimator(props),
                pendingRequestRegistry,
                new UpstreamRequestFactory(objectMapper),
                httpClient,
                admissionExecutor,
                upstreamIoExecutor,
                streamWriterExecutor,
                quotaSyncExecutor,
                scheduler,
                quotaSyncProducer,
                usageRecordWriter,
                reporter,
                props,
                objectMapper
        );
    }

    private MockMvc buildMvc(ChatAdmissionService admissionService) {
        return MockMvcBuilders.standaloneSetup(new ChatController(admissionService, new ChatRequestValidator()))
                .setControllerAdvice(new GlobalExceptionAdvice())
                .build();
    }

    @Test
    void headerParsingBoundariesAndUserKeyStatusMatrixOnChatAndModels() throws Exception {
        String activeKey = "sb-sk-matrix-active-0001";
        String disabledKey = "sb-sk-matrix-disabled-0002";
        String disabledUserActiveKey = "sb-sk-matrix-disabled-user-0003";
        String deletedKeyNotInSnapshot = "sb-sk-matrix-deleted-0004";
        String orphanUserKey = "sb-sk-matrix-orphan-user-0005";

        LocalDateTime winStart = LocalDateTime.of(2026, 12, 30, 0, 0, 0);
        UserIdentity activeUser = new UserIdentity(
                101L, "alice", 1L, "group-a", "active",
                new BigDecimal("10.000000"), "5h", winStart, BigDecimal.ZERO
        );
        UserIdentity disabledUser = new UserIdentity(
                102L, "bob", 1L, "group-a", "disabled",
                new BigDecimal("10.000000"), "5h", winStart, BigDecimal.ZERO
        );
        ModelPolicy model = new ModelPolicy(
                10L, "gpt-4.1", 100L, "mock-provider", upstreamBaseUrl, true,
                "upstream-gpt-4.1", 20L, 600L, 100_000L, 256L, 30L, 5L, 10L,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, "active", List.of("sk-up-1")
        );
        GroupModelPolicy gmA = new GroupModelPolicy(
                1001L, 1L, "group-a", 10L, "gpt-4.1",
                new BigDecimal("100"), 5L, 10L, 20L, 600L, 100_000L
        );

        GatewayConfigSnapshot snap = new GatewayConfigSnapshot(
                Map.of(
                        ChatAdmissionService.sha256Hex(activeKey),
                        new KeyIdentity(201L, 101L, 1L, "sb-sk-matr...0001", "active", "active"),
                        ChatAdmissionService.sha256Hex(disabledKey),
                        new KeyIdentity(202L, 101L, 1L, "sb-sk-matr...0002", "disabled", "active"),
                        ChatAdmissionService.sha256Hex(disabledUserActiveKey),
                        new KeyIdentity(203L, 102L, 1L, "sb-sk-matr...0003", "active", "disabled"),
                        ChatAdmissionService.sha256Hex(orphanUserKey),
                        new KeyIdentity(205L, 999L, 1L, "sb-sk-matr...0005", "active", "active")
                ),
                Map.of(101L, activeUser, 102L, disabledUser),
                Map.of(1L, new GroupPolicy(1L, "group-a", true, 100L)),
                Map.of("gpt-4.1", model),
                Map.of(10L, model),
                Map.of("1:10", gmA),
                List.of(gmA),
                Map.of("service_qps_limit", "500"),
                new BigDecimal("500"),
                "",
                30L, 10L, 100L, 60L, 10L, "fp-matrix", 1L
        );
        when(snapshotStore.get()).thenReturn(snap);

        upstreamHandler.set((ex, auth, body) -> sendNonStreamAnswer(ex, "TRIMMED_OK", 10, 0, 5));
        MockMvc mvc = buildMvc(createAdmissionService());
        String validBody = """
                {"model":"gpt-4.1","messages":[{"role":"user","content":"ping"}],"stream":false}
                """;

        // 1. All invalid/malformed headers must return 401/100001 + WWW-Authenticate: Bearer on BOTH endpoints
        List<String> invalidHeaders = List.of(
                "",
                "Basic dXNlcjpwYXNz",
                "Bearer",
                "Bearer    ",
                "Bearer sb-sk-forged-never-existed",
                "bearer " + activeKey, // case-sensitive scheme check
                "Bearer " + disabledKey,
                "Bearer " + deletedKeyNotInSnapshot,
                "Bearer " + disabledUserActiveKey,
                "Bearer " + orphanUserKey
        );

        // Missing Authorization header
        mvc.perform(get("/v1/models"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_API_KEY))
                .andExpect(content().string(not(containsString("\"type\""))));
        mvc.perform(post("/v1/chat/completions").contentType(MediaType.APPLICATION_JSON).content(validBody))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_API_KEY));

        for (String h : invalidHeaders) {
            mvc.perform(get("/v1/models").header("Authorization", h))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("WWW-Authenticate", "Bearer"))
                    .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_API_KEY))
                    .andExpect(content().string(not(containsString("\"type\""))));

            mvc.perform(post("/v1/chat/completions")
                            .header("Authorization", h)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(validBody))
                    .andExpect(status().isUnauthorized())
                    .andExpect(header().string("WWW-Authenticate", "Bearer"))
                    .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_API_KEY))
                    .andExpect(content().string(not(containsString("\"type\""))));
        }

        // Verify all 11 POST /v1/chat/completions rejections wrote excluded invalid_api_key audit rows
        assertEquals(11, recordedUsageRows.size());
        long rowsWithApiKeyId = recordedUsageRows.stream().filter(r -> r.getApiKeyId() != null).count();
        long rowsWithoutApiKeyId = recordedUsageRows.stream().filter(r -> r.getApiKeyId() == null).count();
        // disabledUserActiveKey (id 203) and orphanUserKey (id 205) pass authenticateKey then fail user status check
        assertEquals(2L, rowsWithApiKeyId);
        assertEquals(9L, rowsWithoutApiKeyId);
        for (UsageRecordRow row : recordedUsageRows) {
            assertEquals("rejected", row.getDisposition());
            assertEquals("invalid_api_key", row.getRejectReason());
            assertEquals(0, row.getCostUsd().compareTo(BigDecimal.ZERO));
        }

        // 2. Missing key + invalid body: validator runs before auth -> 400 / 100006
        mvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messages\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_REQUEST));

        // 3. Padded Bearer token ("Bearer   <key>  ") is trimmed and allowed on BOTH endpoints
        mvc.perform(get("/v1/models").header("Authorization", "Bearer   " + activeKey + "  "))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value("gpt-4.1"));

        MvcResult asyncRes = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer   " + activeKey + "  ")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(request().asyncStarted())
                .andReturn();
        asyncRes.getAsyncResult(10_000L);
        mvc.perform(asyncDispatch(asyncRes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.choices[0].message.content").value("TRIMMED_OK"));
    }

    @Test
    void adminApiKeyLifecycleStateMachineAndSnapshotExclusion() {
        UserGroupMapper groupMapper = mock(UserGroupMapper.class);
        UserMapper userMapper = mock(UserMapper.class);
        ApiKeyMapper apiKeyMapper = mock(ApiKeyMapper.class);
        ProviderMapper providerMapper = mock(ProviderMapper.class);
        ProviderKeyMapper providerKeyMapper = mock(ProviderKeyMapper.class);
        ModelMapper modelMapper = mock(ModelMapper.class);
        GroupModelMapper groupModelMapper = mock(GroupModelMapper.class);
        GatewaySettingMapper settingMapper = mock(GatewaySettingMapper.class);
        UsageRecordMapper usageRecordMapper = mock(UsageRecordMapper.class);
        ConfigSnapshotStore mockStore = mock(ConfigSnapshotStore.class);

        Map<Long, ApiKeyRow> keyDb = new LinkedHashMap<>();
        AtomicLong keySeq = new AtomicLong(500L);
        UserRow alice = new UserRow();
        alice.setId(101L);
        alice.setName("alice");
        alice.setGroupId(1L);
        alice.setStatus("active");
        when(userMapper.selectById(101L)).thenReturn(alice);
        when(userMapper.selectAll()).thenReturn(List.of(alice));

        doAnswer(inv -> {
            ApiKeyRow r = inv.getArgument(0);
            long id = keySeq.incrementAndGet();
            r.setId(id);
            keyDb.put(id, copyKeyRow(r));
            return 1;
        }).when(apiKeyMapper).insert(any(ApiKeyRow.class));
        when(apiKeyMapper.selectById(any(Long.class))).thenAnswer(inv -> {
            ApiKeyRow r = keyDb.get(inv.getArgument(0, Long.class));
            return r == null ? null : copyKeyRow(r);
        });
        doAnswer(inv -> {
            Long id = inv.getArgument(0);
            String st = inv.getArgument(1);
            ApiKeyRow r = keyDb.get(id);
            if (r != null) {
                r.setStatus(st);
            }
            return 1;
        }).when(apiKeyMapper).updateStatusById(any(Long.class), any(String.class));
        when(apiKeyMapper.selectAllNonDeleted()).thenAnswer(inv ->
                keyDb.values().stream()
                        .filter(k -> !"deleted".equals(k.getStatus()))
                        .map(ApiKeyDualMockSimulationTest::copyKeyRow)
                        .toList()
        );

        AdminService adminService = new AdminService(
                groupMapper, userMapper, apiKeyMapper, providerMapper, providerKeyMapper,
                modelMapper, groupModelMapper, settingMapper, usageRecordMapper,
                new AdminRequestValidator(), mockStore, fakeLimiter, mock(RedissonClient.class),
                TestFixtures.defaultProperties()
        );

        // Create 3 keys: k1 stays active, k2 disabled, k3 soft-deleted
        CreateKeyResp k1 = adminService.createApiKey(new CreateKeyReq(101L, "k-active"));
        CreateKeyResp k2 = adminService.createApiKey(new CreateKeyReq(101L, "k-disabled"));
        CreateKeyResp k3 = adminService.createApiKey(new CreateKeyReq(101L, "k-deleted"));

        // Invalid status update -> 400 / 400001
        BizException badStatus = assertThrows(BizException.class,
                () -> adminService.updateApiKeyStatus(k2.key().id(), new StatusUpdateReq("deleted")));
        assertEquals(400, badStatus.getHttpStatus());
        assertEquals(GatewayErrorCodes.ADMIN_INVALID_PARAM, badStatus.getCode());

        // Disable k2, soft-delete k3
        assertEquals("disabled", adminService.updateApiKeyStatus(k2.key().id(), new StatusUpdateReq("disabled")).status());
        adminService.deleteApiKey(k3.key().id());

        // Updating or deleting already-deleted / nonexistent key -> 404 / 400004
        BizException updateDeleted = assertThrows(BizException.class,
                () -> adminService.updateApiKeyStatus(k3.key().id(), new StatusUpdateReq("active")));
        assertEquals(404, updateDeleted.getHttpStatus());
        assertEquals(GatewayErrorCodes.TARGET_NOT_FOUND, updateDeleted.getCode());

        BizException deleteAgain = assertThrows(BizException.class, () -> adminService.deleteApiKey(k3.key().id()));
        assertEquals(404, deleteAgain.getHttpStatus());
        assertEquals(GatewayErrorCodes.TARGET_NOT_FOUND, deleteAgain.getCode());

        BizException missingKey = assertThrows(BizException.class, () -> adminService.deleteApiKey(99999L));
        assertEquals(404, missingKey.getHttpStatus());

        // Build real ConfigSnapshotStore snapshot -> ONLY active k1 may be indexed in byKeyHash
        UserGroupRow g1 = new UserGroupRow();
        g1.setId(1L);
        g1.setName("group-a");
        g1.setIsDefault(1);
        when(groupMapper.selectAll()).thenReturn(List.of(g1));
        when(providerMapper.selectAll()).thenReturn(List.of());
        when(providerKeyMapper.selectAll()).thenReturn(List.of());
        when(modelMapper.selectAll()).thenReturn(List.of());
        when(groupModelMapper.selectAll()).thenReturn(List.of());
        GatewaySettingRow qps = new GatewaySettingRow();
        qps.setId(1L);
        qps.setSettingKey("service_qps_limit");
        qps.setSettingValue("500");
        qps.setValueType("number");
        when(settingMapper.selectAllForSnapshot()).thenReturn(List.of(qps));

        ConfigSnapshotStore realStore = new ConfigSnapshotStore(
                mock(DataInitializer.class),
                groupMapper, userMapper, apiKeyMapper, providerMapper, providerKeyMapper,
                modelMapper, groupModelMapper, settingMapper,
                new ServiceQpsGuard(new BigDecimal("500")), mock(RedissonClient.class),
                TestFixtures.defaultProperties(), objectMapper
        );
        try {
            realStore.reloadNow();
            GatewayConfigSnapshot snap = realStore.get();
            assertNotNull(snap.byKeyHash().get(ChatAdmissionService.sha256Hex(k1.plainKey())));
            assertNull(snap.byKeyHash().get(ChatAdmissionService.sha256Hex(k2.plainKey())));
            assertNull(snap.byKeyHash().get(ChatAdmissionService.sha256Hex(k3.plainKey())));
            assertEquals(1, snap.byKeyHash().size());

            // Re-enable k2 -> immediately appears in snapshot
            adminService.updateApiKeyStatus(k2.key().id(), new StatusUpdateReq("active"));
            realStore.reloadNow();
            assertNotNull(realStore.get().byKeyHash().get(ChatAdmissionService.sha256Hex(k2.plainKey())));
            assertEquals(2, realStore.get().byKeyHash().size());
        } finally {
            realStore.destroy();
        }
    }

    @Test
    void upstreamProviderKeyToMockAnswerMapVerifiesRoundRobinZeroLeakageAndKeyRemoval() throws Exception {
        int providerKeyCount = MockCorpusLoader.resolveIntProp(MockCorpusLoader.PROVIDER_KEY_COUNT_PROP, 6, 4, 200);
        List<String> corpus = MockCorpusLoader.loadConfiguredCorpus().orElse(List.of());

        List<String> allProviderKeys = new ArrayList<>();
        Map<String, String> providerKeyToMockAnswer = new LinkedHashMap<>();
        for (int i = 0; i < providerKeyCount; i++) {
            String pKey = String.format("sk-prov-sim-%03d", i + 1);
            allProviderKeys.add(pKey);
            String answer = corpus.isEmpty()
                    ? "[PROV_MOCK_ANS_" + (i + 1) + "] response-from-key-" + (i + 1)
                    : String.format("[CORPUS_PROV#%03d] %s", i + 1, corpus.get(i % corpus.size()));
            providerKeyToMockAnswer.put(pKey, answer);
        }

        // Upstream reads Authorization: Bearer <providerKey> directly and returns its bound mock answer
        upstreamHandler.set((ex, authHeader, reqBody) -> {
            assertNotNull(authHeader, "Upstream must receive Authorization header");
            assertTrue(authHeader.startsWith("Bearer "), "Upstream auth must be Bearer: " + authHeader);
            String receivedKey = authHeader.substring(7).trim();
            assertFalse(receivedKey.startsWith("sb-sk-"), "Downstream user API key leaked to upstream: " + receivedKey);
            String mockAnswer = providerKeyToMockAnswer.get(receivedKey);
            assertNotNull(mockAnswer, "Unexpected upstream provider key: " + receivedKey);

            JsonNode req = objectMapper.readTree(reqBody);
            boolean stream = req.path("stream").asBoolean(false);
            long compTokens = Math.max(10L, mockAnswer.length() / 3L);
            if (stream) {
                sendSseAnswer(ex, mockAnswer, 0L, 0L, 20L, 0L, compTokens);
            } else {
                sendNonStreamAnswer(ex, mockAnswer, 20L, 0L, compTokens);
            }
        });

        when(snapshotStore.get()).thenReturn(TestFixtures.snapshotWithUpstream(
                upstreamBaseUrl, true, 30L, 10L, 60L, allProviderKeys
        ));
        ChatAdmissionService admissionService = createAdmissionService();
        MockMvc mvc = buildMvc(admissionService);

        // Fire 2*N non-stream + N stream requests = 3*N total -> each of N provider keys must be hit exactly 3 times
        int totalCalls = providerKeyCount * 3;
        int nonStreamCalls = providerKeyCount * 2;
        Map<String, Integer> answerHitCounts = new HashMap<>();
        for (int i = 0; i < totalCalls; i++) {
            boolean stream = (i >= nonStreamCalls);
            String body = "{\"model\":\"gpt-4.1\",\"messages\":[{\"role\":\"user\",\"content\":\"req-" + i
                    + "\"}],\"stream\":" + stream + "}";
            MvcResult asyncRes = mvc.perform(post("/v1/chat/completions")
                            .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(request().asyncStarted())
                    .andReturn();
            asyncRes.getAsyncResult(10_000L);
            MvcResult done = mvc.perform(asyncDispatch(asyncRes))
                    .andExpect(status().isOk())
                    .andReturn();
            String content = stream
                    ? extractSseText(done.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    : objectMapper.readTree(done.getResponse().getContentAsString(StandardCharsets.UTF_8))
                            .at("/choices/0/message/content").asText();
            answerHitCounts.merge(content, 1, Integer::sum);
        }

        assertEquals(providerKeyCount, answerHitCounts.size(),
                "All " + providerKeyCount + " provider-key mock answers must be served");
        for (String expectedAns : providerKeyToMockAnswer.values()) {
            assertEquals(3, answerHitCounts.getOrDefault(expectedAns, 0),
                    "Expected strict Round-Robin count 3 for provider key answer");
        }

        // Remove 2 provider keys (simulating hot disable of index 1 and index N-2)
        String removedA = allProviderKeys.get(1);
        String removedB = allProviderKeys.get(providerKeyCount - 2);
        List<String> reducedKeys = allProviderKeys.stream()
                .filter(k -> !k.equals(removedA) && !k.equals(removedB))
                .toList();
        when(snapshotStore.get()).thenReturn(TestFixtures.snapshotWithUpstream(
                upstreamBaseUrl, true, 30L, 10L, 60L, reducedKeys
        ));
        Map<String, Integer> reducedHits = new HashMap<>();
        int reducedCalls = reducedKeys.size() * 3;
        for (int i = 0; i < reducedCalls; i++) {
            String body = "{\"model\":\"gpt-4.1\",\"messages\":[{\"role\":\"user\",\"content\":\"reduced-" + i
                    + "\"}],\"stream\":false}";
            MvcResult asyncRes = mvc.perform(post("/v1/chat/completions")
                            .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(request().asyncStarted())
                    .andReturn();
            asyncRes.getAsyncResult(10_000L);
            MvcResult done = mvc.perform(asyncDispatch(asyncRes)).andExpect(status().isOk()).andReturn();
            String content = objectMapper.readTree(done.getResponse().getContentAsString(StandardCharsets.UTF_8))
                    .at("/choices/0/message/content").asText();
            reducedHits.merge(content, 1, Integer::sum);
        }
        assertFalse(reducedHits.containsKey(providerKeyToMockAnswer.get(removedA)));
        assertFalse(reducedHits.containsKey(providerKeyToMockAnswer.get(removedB)));
        assertEquals(reducedKeys.size(), reducedHits.size());
        for (String k : reducedKeys) {
            assertEquals(3, reducedHits.getOrDefault(providerKeyToMockAnswer.get(k), 0));
        }

        // Confirm zero downstream sb-sk-* keys ever reached upstream
        assertTrue(seenUpstreamAuthHeaders.stream().noneMatch(h -> h.contains("sb-sk-")));
    }

    @Test
    void fabricatedUserApiKeysConcurrentMixedStreamAndNonStreamZeroCrossTalk() throws Exception {
        int userKeyCount = MockCorpusLoader.resolveIntProp(MockCorpusLoader.KEY_COUNT_PROP, 16, 4, 500);
        List<String> corpus = MockCorpusLoader.loadConfiguredCorpus().orElse(List.of());
        int distinctUsers = Math.max(1, (userKeyCount * 3) / 4);

        List<UserKeyProfile> profiles = new ArrayList<>();
        Map<String, UserKeyProfile> byPromptTag = new ConcurrentHashMap<>();
        Map<String, KeyIdentity> keyMap = new LinkedHashMap<>();
        Map<Long, UserIdentity> userMap = new LinkedHashMap<>();
        LocalDateTime winStart = LocalDateTime.of(2026, 12, 30, 0, 0, 0);

        for (int i = 1; i <= userKeyCount; i++) {
            long userId = 1000L + ((i - 1) % distinctUsers) + 1;
            long apiKeyId = 2000L + i;
            String plainKey = String.format("sb-sk-sim-user-%04d-abcdef0123456789", i);
            String promptTag = String.format("TAG_KEY_%04d", i);
            String mockAnswer = corpus.isEmpty()
                    ? String.format("[ANS_%04d] 专属回答|key=%d|user=%d|payload=chunkA-chunkB-end", i, apiKeyId, userId)
                    : String.format("[CORPUS_USER#%04d|key=%d] %s", i, apiKeyId, corpus.get((i - 1) % corpus.size()));
            boolean stream = (i % 2 == 0);
            long ttftMs = corpus.isEmpty() ? (10L + (i % 5) * 10L) : (5L + (i % 4) * 5L);
            long chunkMs = stream ? (corpus.isEmpty() ? 5L : 2L) : 0L;
            long promptTok = 100L + (i % 20) * 10L;
            long cachedTok = (i % 3 == 0) ? 40L : 0L;
            long compTok = corpus.isEmpty() ? (20L + i * 5L) : Math.max(10L, mockAnswer.length() / 3L);

            UserKeyProfile p = new UserKeyProfile(
                    userId, apiKeyId, plainKey, promptTag, mockAnswer, stream,
                    ttftMs, chunkMs, promptTok, cachedTok, compTok
            );
            profiles.add(p);
            byPromptTag.put(promptTag, p);
            keyMap.put(ChatAdmissionService.sha256Hex(plainKey),
                    new KeyIdentity(apiKeyId, userId, 1L, "sb-sk-sim..." + String.format("%04d", i), "active", "active"));
            userMap.putIfAbsent(userId, new UserIdentity(
                    userId, "sim_user_" + userId, 1L, "group-a", "active",
                    new BigDecimal("100.000000"), "5h", winStart, BigDecimal.ZERO
            ));
        }

        List<String> upstreamKeys = List.of("sk-up-pool-a", "sk-up-pool-b", "sk-up-pool-c", "sk-up-pool-d");
        long capConc = Math.max(50L, userKeyCount * 2L);
        ModelPolicy model = new ModelPolicy(
                10L, "gpt-4.1", 100L, "mock-provider", upstreamBaseUrl, true,
                "upstream-gpt-4.1", capConc, capConc * 200L, capConc * 50_000L, 4096L, 30L, 20L, 10L,
                new BigDecimal("3.0"), new BigDecimal("0.3"), new BigDecimal("15.0"),
                "active", upstreamKeys
        );
        GroupModelPolicy gmA = new GroupModelPolicy(
                1001L, 1L, "group-a", 10L, "gpt-4.1",
                new BigDecimal("100"), 20L, 40L, capConc, capConc * 200L, capConc * 50_000L
        );
        GatewayConfigSnapshot snap = new GatewayConfigSnapshot(
                keyMap, userMap,
                Map.of(1L, new GroupPolicy(1L, "group-a", true, 100L)),
                Map.of("gpt-4.1", model),
                Map.of(10L, model),
                Map.of("1:10", gmA),
                List.of(gmA),
                Map.of("service_qps_limit", "5000"),
                new BigDecimal("5000"),
                "",
                30L, 10L, 100L, 60L, 10L, "fp-sim-" + userKeyCount, 1L
        );
        when(snapshotStore.get()).thenReturn(snap);

        // Upstream resolves promptTag -> unique mock answer + delays + token usage, while enforcing zero sb-sk leakage
        upstreamHandler.set((ex, authHeader, reqBody) -> {
            assertNotNull(authHeader);
            assertFalse(authHeader.contains("sb-sk-"), "User API key must NEVER be forwarded to upstream!");
            JsonNode req = objectMapper.readTree(reqBody);
            String prompt = req.at("/messages/0/content").asText();
            UserKeyProfile profile = byPromptTag.get(prompt);
            assertNotNull(profile, "Unknown promptTag at upstream: " + prompt);
            boolean stream = req.path("stream").asBoolean(false);
            if (stream) {
                sendSseAnswer(ex, profile.expectedAnswer(), profile.firstByteDelayMs(), profile.chunkDelayMs(),
                        profile.promptTokens(), profile.cachedTokens(), profile.completionTokens());
            } else {
                if (profile.firstByteDelayMs() > 0) {
                    try {
                        Thread.sleep(profile.firstByteDelayMs());
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
                sendNonStreamAnswer(ex, profile.expectedAnswer(),
                        profile.promptTokens(), profile.cachedTokens(), profile.completionTokens());
            }
        });

        ChatAdmissionService admissionService = createAdmissionService();
        MockMvc mvc = buildMvc(admissionService);

        int rounds = (userKeyCount <= 40) ? 2 : 1;
        int expectedTotal = userKeyCount * rounds;
        ExecutorService clientPool = Executors.newFixedThreadPool(Math.min(24, userKeyCount));
        CountDownLatch startGate = new CountDownLatch(1);
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        try {
            for (int round = 0; round < rounds; round++) {
                for (UserKeyProfile p : profiles) {
                    futures.add(CompletableFuture.runAsync(() -> {
                        try {
                            startGate.await(5, TimeUnit.SECONDS);
                            String body = "{\"model\":\"gpt-4.1\",\"messages\":[{\"role\":\"user\",\"content\":\""
                                    + p.promptTag() + "\"}],\"stream\":" + p.stream() + "}";
                            MvcResult asyncRes = mvc.perform(post("/v1/chat/completions")
                                            .header("Authorization", "Bearer " + p.plainKey())
                                            .contentType(MediaType.APPLICATION_JSON)
                                            .content(body))
                                    .andExpect(request().asyncStarted())
                                    .andReturn();
                            asyncRes.getAsyncResult(15_000L);
                            MvcResult done = mvc.perform(asyncDispatch(asyncRes))
                                    .andExpect(status().isOk())
                                    .andReturn();
                            String actual = p.stream()
                                    ? extractSseText(done.getResponse().getContentAsString(StandardCharsets.UTF_8))
                                    : objectMapper.readTree(done.getResponse().getContentAsString(StandardCharsets.UTF_8))
                                            .at("/choices/0/message/content").asText();
                            assertEquals(p.expectedAnswer(), actual,
                                    "Cross-talk detected for key " + p.apiKeyId() + " (" + p.promptTag() + ")");
                        } catch (Exception ex) {
                            throw new RuntimeException(ex);
                        }
                    }, clientPool));
                }
            }
            startGate.countDown();
            long waitSec = Math.max(25L, expectedTotal);
            for (CompletableFuture<Void> f : futures) {
                f.get(waitSec, TimeUnit.SECONDS);
            }
        } finally {
            clientPool.shutdownNow();
        }

        // Wait until all async UsageRecordRow entries are recorded & verify exact per-key attribution
        waitUntil(() -> recordedUsageRows.size() == expectedTotal, 5000L);
        Map<Long, List<UsageRecordRow>> byKeyId = new HashMap<>();
        for (UsageRecordRow row : recordedUsageRows) {
            assertEquals("direct_allow", row.getDisposition());
            byKeyId.computeIfAbsent(row.getApiKeyId(), k -> new ArrayList<>()).add(row);
        }
        assertEquals(userKeyCount, byKeyId.size());
        for (UserKeyProfile p : profiles) {
            List<UsageRecordRow> rows = byKeyId.get(p.apiKeyId());
            assertNotNull(rows, "Missing usage records for apiKeyId=" + p.apiKeyId());
            assertEquals(rounds, rows.size(), "Expected " + rounds + " usage records for apiKeyId=" + p.apiKeyId());
            for (UsageRecordRow r : rows) {
                assertEquals(p.userId(), r.getUserId());
                assertEquals(p.promptTokens(), r.getInputTokens());
                assertEquals(p.cachedTokens(), r.getCachedInputTokens());
                assertEquals(p.completionTokens(), r.getOutputTokens());
            }
        }
    }

    private void sendNonStreamAnswer(
            HttpExchange exchange, String content, long promptTokens, long cachedTokens, long completionTokens
    ) throws IOException {
        String escaped = objectMapper.writeValueAsString(content);
        String json = "{\"id\":\"chatcmpl-sim\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,"
                + "\"message\":{\"role\":\"assistant\",\"content\":" + escaped + "},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":" + promptTokens
                + ",\"completion_tokens\":" + completionTokens
                + ",\"total_tokens\":" + (promptTokens + completionTokens)
                + ",\"prompt_tokens_details\":{\"cached_tokens\":" + cachedTokens + "}}}";
        sendJson(exchange, 200, json);
    }

    private void sendSseAnswer(
            HttpExchange exchange, String fullText, long firstByteDelayMs, long chunkDelayMs,
            long promptTokens, long cachedTokens, long completionTokens
    ) throws IOException {
        if (firstByteDelayMs > 0) {
            try {
                Thread.sleep(firstByteDelayMs);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream os = exchange.getResponseBody()) {
            int targetChunks = fullText.length() > 300 ? 8 : 4;
            for (String part : MockCorpusLoader.splitSurrogateSafeChunks(fullText, targetChunks)) {
                String piece = objectMapper.writeValueAsString(part);
                String chunk = "data: {\"id\":\"chatcmpl-sse\",\"choices\":[{\"index\":0,\"delta\":{\"content\":"
                        + piece + "}}]}\n\n";
                os.write(chunk.getBytes(StandardCharsets.UTF_8));
                os.flush();
                if (chunkDelayMs > 0) {
                    try {
                        Thread.sleep(chunkDelayMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            }
            String usageFrame = "data: {\"id\":\"chatcmpl-sse\",\"choices\":[],\"usage\":{"
                    + "\"prompt_tokens\":" + promptTokens
                    + ",\"completion_tokens\":" + completionTokens
                    + ",\"total_tokens\":" + (promptTokens + completionTokens)
                    + ",\"prompt_tokens_details\":{\"cached_tokens\":" + cachedTokens + "}}}\n\n";
            os.write(usageFrame.getBytes(StandardCharsets.UTF_8));
            os.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));
            os.flush();
        }
    }

    private String extractSseText(String rawSse) throws Exception {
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
            JsonNode node = objectMapper.readTree(payload);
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

    private static ApiKeyRow copyKeyRow(ApiKeyRow src) {
        ApiKeyRow copy = new ApiKeyRow();
        copy.setId(src.getId());
        copy.setUserId(src.getUserId());
        copy.setName(src.getName());
        copy.setKeyPrefix(src.getKeyPrefix());
        copy.setKeyHash(src.getKeyHash());
        copy.setStatus(src.getStatus());
        return copy;
    }

    private static void waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) {
                return;
            }
            Thread.sleep(20L);
        }
        assertTrue(cond.getAsBoolean(), "Condition not met within " + timeoutMs + "ms");
    }

    static class AllowAllRateLimiterFacade implements RateLimiterFacade {
        @Override
        public AcquireDecision acquireOrEnqueue(AcquireCommand command) {
            LeaseHandle lease = new LeaseHandle(
                    command.requestId(), command.userId(), command.groupId(),
                    command.modelId(), command.estTokens(), command.groupTpm()
            );
            return new AcquireDecision("DIRECT_GRANTED", "none", null, lease);
        }

        @Override
        public AcquireDecision acquireOrEnqueueWithPublish(AcquireCommand command, String modelCode, String groupName) {
            return acquireOrEnqueue(command);
        }

        @Override
        public CancelResult cancelTicket(String requestId, String targetState) {
            return new CancelResult("CANCELLED_IN_QUEUE", targetState);
        }

        @Override
        public void releaseAndSettle(LeaseHandle lease, long actualTokens) {}

        @Override
        public void promoteToFormalLease(LeaseHandle lease) {}

        @Override
        public int renewLeases(List<LeaseHandle> activeLeases) {
            return activeLeases == null ? 0 : activeLeases.size();
        }

        @Override
        public BigDecimal reportUpstream429(long modelId) {
            return new BigDecimal("0.800000");
        }

        @Override
        public QuotaResult quota(QuotaCommand command) {
            long usedAfter = command.initUsedMicro() + command.deltaMicro();
            long remaining = command.quotaLimitMicro() == -1L
                    ? -1L
                    : Math.max(0L, command.quotaLimitMicro() - usedAfter);
            return new QuotaResult(true, command.quotaLimitMicro(), usedAfter, remaining,
                    command.initWindowStartMs(), command.initWindowStartMs() + command.periodMs());
        }

        @Override
        public void shutdown(Duration timeout) {}
    }
}
