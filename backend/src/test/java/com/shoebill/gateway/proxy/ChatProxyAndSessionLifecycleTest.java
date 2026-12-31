package com.shoebill.gateway.proxy;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.TestFixtures;
import com.shoebill.gateway.config.GatewayErrorCodes;
import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import com.shoebill.gateway.quota.QuotaSyncProducer;
import com.shoebill.gateway.records.UsageRecordWriter;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.gateway.web.GlobalExceptionAdvice;
import com.shoebill.ratelimiter.AcquireCommand;
import com.shoebill.ratelimiter.AcquireDecision;
import com.shoebill.ratelimiter.CancelResult;
import com.shoebill.ratelimiter.LeaseHandle;
import com.shoebill.ratelimiter.QuotaCommand;
import com.shoebill.ratelimiter.QuotaResult;
import com.shoebill.ratelimiter.RateLimiterFacade;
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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.request.async.DeferredResult;

/**
 * L1 end-to-end component tests for Core Chains L2, L3 (handoff/cancel/timeout), L4 (429/5xx/cancel/detach),
 * L5 (3-tier billing & single-record concurrency guard), and L6 (executor saturation Fail-Closed).
 * Uses an embedded JDK HttpServer as upstream — zero external Redis/MySQL/RocketMQ required.
 */
class ChatProxyAndSessionLifecycleTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer upstreamServer;
    private String upstreamBaseUrl;
    private final AtomicReference<UpstreamHandler> upstreamHandler = new AtomicReference<>();
    private final List<String> seenUpstreamAuthHeaders = new CopyOnWriteArrayList<>();
    private final List<String> seenUpstreamBodies = new CopyOnWriteArrayList<>();
    private final AtomicInteger upstreamRequestCount = new AtomicInteger(0);

    private SimpleMeterRegistry meterRegistry;
    private ShoebillReporter reporter;
    private ConfigSnapshotStore snapshotStore;
    private PendingRequestRegistry pendingRequestRegistry;
    private RecordingRateLimiterFacade fakeLimiter;
    private List<UsageRecordRow> recordedUsageRows;
    private UsageRecordWriter usageRecordWriter;
    private List<QuotaSyncCall> recordedQuotaSyncs;
    private QuotaSyncProducer quotaSyncProducer;
    private ExecutorService admissionExecutor;
    private ExecutorService upstreamIoExecutor;
    private ExecutorService streamWriterExecutor;
    private ExecutorService quotaSyncExecutor;
    private ScheduledExecutorService scheduler;
    private HttpClient httpClient;

    @FunctionalInterface
    interface UpstreamHandler {
        void handle(HttpExchange exchange, String requestBody) throws IOException;
    }

    record QuotaSyncCall(long userId, long windowStartMs, BigDecimal usedUsd) {}

    record ReleaseCall(String requestId, long actualTokens) {}

    record CancelCall(String requestId, String targetState) {}

    @BeforeEach
    void setUp() throws Exception {
        seenUpstreamAuthHeaders.clear();
        seenUpstreamBodies.clear();
        upstreamRequestCount.set(0);

        upstreamServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        upstreamServer.setExecutor(Executors.newCachedThreadPool());
        upstreamServer.createContext("/v1/chat/completions", exchange -> {
            upstreamRequestCount.incrementAndGet();
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            if (auth != null) {
                seenUpstreamAuthHeaders.add(auth);
            }
            String reqBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seenUpstreamBodies.add(reqBody);
            UpstreamHandler handler = upstreamHandler.get();
            if (handler == null) {
                sendJson(exchange, 500, "{\"error\":{\"message\":\"no handler\"}}");
                return;
            }
            handler.handle(exchange, reqBody);
        });
        upstreamServer.start();
        upstreamBaseUrl = "http://127.0.0.1:" + upstreamServer.getAddress().getPort() + "/v1";

        meterRegistry = new SimpleMeterRegistry();
        reporter = ReporterModuleFactory.create(meterRegistry, "gw-test-1");
        snapshotStore = mock(ConfigSnapshotStore.class);
        pendingRequestRegistry = new PendingRequestRegistry();
        fakeLimiter = new RecordingRateLimiterFacade();

        recordedUsageRows = new CopyOnWriteArrayList<>();
        usageRecordWriter = new UsageRecordWriter(null, TestFixtures.defaultProperties()) {
            @Override
            public boolean enqueue(UsageRecordRow row) {
                recordedUsageRows.add(row);
                return true;
            }
        };

        recordedQuotaSyncs = new CopyOnWriteArrayList<>();
        quotaSyncProducer = new QuotaSyncProducer(fakeLimiter, objectMapper) {
            @Override
            public void enqueueUserQuotaSync(long userId, long windowStartMs, BigDecimal quotaUsedUsd) {
                recordedQuotaSyncs.add(new QuotaSyncCall(userId, windowStartMs, quotaUsedUsd));
            }
        };

        admissionExecutor = Executors.newFixedThreadPool(8);
        upstreamIoExecutor = Executors.newFixedThreadPool(8);
        streamWriterExecutor = Executors.newFixedThreadPool(8);
        quotaSyncExecutor = Executors.newFixedThreadPool(4);
        scheduler = Executors.newScheduledThreadPool(4);
        httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .executor(upstreamIoExecutor)
                .build();

        configureSnapshot(true, 10L, 5L, 10L, List.of("up-k1", "up-k2", "up-k3"));
    }

    @AfterEach
    void tearDown() {
        if (upstreamServer != null) {
            upstreamServer.stop(0);
        }
        admissionExecutor.shutdownNow();
        upstreamIoExecutor.shutdownNow();
        streamWriterExecutor.shutdownNow();
        quotaSyncExecutor.shutdownNow();
        scheduler.shutdownNow();
    }

    private void configureSnapshot(
            boolean supportsCancel,
            long maxExecSeconds,
            long maxWaitSeconds,
            long hardCapSeconds,
            List<String> upstreamKeys
    ) {
        GatewayConfigSnapshot snap = TestFixtures.snapshotWithUpstream(
                upstreamBaseUrl, supportsCancel, maxExecSeconds, maxWaitSeconds, hardCapSeconds, upstreamKeys
        );
        when(snapshotStore.get()).thenReturn(snap);
    }

    private ChatAdmissionService newAdmissionService(ExecutorService customAdmissionExecutor) {
        ShoebillProperties props = TestFixtures.defaultProperties();
        return new ChatAdmissionService(
                snapshotStore,
                fakeLimiter,
                new TokenEstimator(props),
                pendingRequestRegistry,
                new UpstreamRequestFactory(objectMapper),
                httpClient,
                customAdmissionExecutor != null ? customAdmissionExecutor : admissionExecutor,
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

    private MockMvc buildMvc(ChatAdmissionService service) {
        ChatController chatController = new ChatController(service, new ChatRequestValidator());
        InternalGrantController grantController = new InternalGrantController(
                TestFixtures.defaultProperties(),
                pendingRequestRegistry,
                fakeLimiter,
                admissionExecutor
        );
        return MockMvcBuilders.standaloneSetup(chatController, grantController)
                .setControllerAdvice(new GlobalExceptionAdvice())
                .build();
    }

    @Test
    void nonStreamDirectAllowRewritesModelSettlesThreeTierUsdCostAndDeductsQuota() throws Exception {
        upstreamHandler.set((ex, reqBody) -> sendJson(ex, 200, """
                {
                  "id": "chatcmpl-1",
                  "object": "chat.completion",
                  "choices": [{"index": 0, "message": {"role": "assistant", "content": "ok"}, "finish_reason": "stop"}],
                  "usage": {
                    "prompt_tokens": 1000,
                    "completion_tokens": 200,
                    "total_tokens": 1200,
                    "prompt_tokens_details": {"cached_tokens": 603}
                  }
                }
                """));

        ChatAdmissionService service = newAdmissionService(null);
        MockMvc mvc = buildMvc(service);

        MvcResult asyncResult = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "model": "gpt-4.1",
                                  "messages": [{"role": "user", "content": "hello"}],
                                  "stream": false,
                                  "reasoning_effort": "high"
                                }
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        asyncResult.getAsyncResult(5000L);

        mvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("chatcmpl-1"));

        // Verify upstream received rewritten upstream_model
        JsonNode sentBody = objectMapper.readTree(seenUpstreamBodies.get(0));
        assertEquals("upstream-gpt-4.1", sentBody.get("model").asText());

        // Wait briefly for async quota deduction
        waitUntil(() -> !recordedQuotaSyncs.isEmpty(), 3000L);

        assertEquals(1, recordedUsageRows.size());
        UsageRecordRow row = recordedUsageRows.get(0);
        assertEquals("direct_allow", row.getDisposition());
        assertEquals(1, row.getIsSuccess());
        assertEquals("high", row.getReasoningEffort());
        assertEquals(1000L, row.getInputTokens());
        assertEquals(603L, row.getCachedInputTokens());
        assertEquals(200L, row.getOutputTokens());
        // (397*3 + 603*0.3 + 200*15) / 1e6 = 0.0043719 -> CEIL 0.004372
        assertEquals(0, new BigDecimal("0.004372").compareTo(row.getCostUsd()));

        assertEquals(1, fakeLimiter.releaseCalls.size());
        assertEquals(1200L, fakeLimiter.releaseCalls.get(0).actualTokens());
        assertEquals(1, recordedQuotaSyncs.size());
        assertEquals(101L, recordedQuotaSyncs.get(0).userId());
        assertEquals(0, new BigDecimal("0.004372").compareTo(recordedQuotaSyncs.get(0).usedUsd()));
    }

    @Test
    void streamDirectAllowInjectsIncludeUsageAndForwardsSseToDone() throws Exception {
        upstreamHandler.set((ex, reqBody) -> {
            ex.getResponseHeaders().set("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream os = ex.getResponseBody()) {
                writeSse(os, "{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"hi \"}}]}");
                writeSse(os, "{\"id\":\"c1\",\"choices\":[{\"index\":0,\"delta\":{\"content\":\"there\"},\"finish_reason\":\"stop\"}]}");
                writeSse(os, "{\"id\":\"c1\",\"choices\":[],\"usage\":{\"prompt_tokens\":500,\"completion_tokens\":50,\"total_tokens\":550,\"prompt_cache_hit_tokens\":200}}");
                writeSse(os, "[DONE]");
            }
        });

        ChatAdmissionService service = newAdmissionService(null);
        MockMvc mvc = buildMvc(service);

        MvcResult asyncResult = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"stream me"}],"stream":true}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        asyncResult.getAsyncResult(5000L);

        String sseOutput = mvc.perform(asyncDispatch(asyncResult))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(sseOutput.contains("hi "), "SSE body should contain chunk: " + sseOutput);
        assertTrue(sseOutput.contains("[DONE]"), "SSE body should end with [DONE]: " + sseOutput);

        JsonNode sentBody = objectMapper.readTree(seenUpstreamBodies.get(0));
        assertTrue(sentBody.path("stream_options").path("include_usage").asBoolean(false));

        waitUntil(() -> !recordedUsageRows.isEmpty(), 3000L);
        UsageRecordRow row = recordedUsageRows.get(0);
        assertEquals("direct_allow", row.getDisposition());
        assertEquals(500L, row.getInputTokens());
        assertEquals(200L, row.getCachedInputTokens());
        assertEquals(50L, row.getOutputTokens());
    }

    @Test
    void multiKeyRoundRobinAndZeroUpstreamKeysFallback() throws Exception {
        upstreamHandler.set((ex, reqBody) -> sendJson(ex, 200, """
                {"id":"rr","choices":[{"index":0,"message":{"role":"assistant","content":"ok"}}],
                 "usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}
                """));

        ChatAdmissionService service = newAdmissionService(null);
        MockMvc mvc = buildMvc(service);
        for (int i = 0; i < 6; i++) {
            MvcResult res = mvc.perform(post("/v1/chat/completions")
                            .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {"model":"gpt-4.1","messages":[{"role":"user","content":"rr"}],"stream":false}
                                    """))
                    .andExpect(request().asyncStarted())
                    .andReturn();
            res.getAsyncResult(5000L);
            mvc.perform(asyncDispatch(res)).andExpect(status().isOk());
        }
        assertEquals(List.of("Bearer up-k1", "Bearer up-k2", "Bearer up-k3",
                "Bearer up-k1", "Bearer up-k2", "Bearer up-k3"), seenUpstreamAuthHeaders);

        // Zero active upstream keys -> 502 / 300002 + lease released with 0 actual tokens
        configureSnapshot(true, 10L, 5L, 10L, List.of());
        fakeLimiter.releaseCalls.clear();
        MvcResult noKeyRes = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"no-key"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        noKeyRes.getAsyncResult(5000L);
        mvc.perform(asyncDispatch(noKeyRes))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.UPSTREAM_ERROR));
        waitUntil(() -> !fakeLimiter.releaseCalls.isEmpty(), 3000L);
        assertEquals(1, fakeLimiter.releaseCalls.size());
        assertEquals(0L, fakeLimiter.releaseCalls.get(0).actualTokens());
    }

    @Test
    void quotaInsufficientUnlimitedAndAdmissionRejectionCodes() throws Exception {
        ChatAdmissionService service = newAdmissionService(null);
        MockMvc mvc = buildMvc(service);

        // 1. Insufficient quota -> 403 / 100005 with remaining_quota_usd & reset_time, no type
        fakeLimiter.quotaHandler = cmd -> new QuotaResult(false, 1_000_000L, 1_000_000L, 0L, 1_700_000_000_000L, 1_700_018_000_000L);
        MvcResult qRes = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"hi"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        qRes.getAsyncResult(5000L);
        mvc.perform(asyncDispatch(qRes))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INSUFFICIENT_QUOTA))
                .andExpect(jsonPath("$.error.remaining_quota_usd").value(0))
                .andExpect(jsonPath("$.error.reset_time").isNotEmpty())
                .andExpect(content().string(not(containsString("\"type\""))));
        assertEquals("insufficient_quota", recordedUsageRows.get(0).getRejectReason());
        assertNull(recordedUsageRows.get(0).getTriggerCondition());

        // 2. Unlimited user (quotaLimit == null) skips quota check & deduct completely
        fakeLimiter.quotaCalls.clear();
        upstreamHandler.set((ex, reqBody) -> sendJson(ex, 200, """
                {"id":"unlim","choices":[{"index":0,"message":{"role":"assistant","content":"ok"}}],
                 "usage":{"prompt_tokens":100,"completion_tokens":100,"total_tokens":200}}
                """));
        MvcResult uRes = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.UNLIMITED_USER_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"hi"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        uRes.getAsyncResult(5000L);
        mvc.perform(asyncDispatch(uRes)).andExpect(status().isOk());
        Thread.sleep(100L);
        assertTrue(fakeLimiter.quotaCalls.isEmpty(), "Unlimited user must not invoke quota Lua");
        assertTrue(recordedQuotaSyncs.isEmpty(), "Unlimited user must not emit quota sync");

        // 3. REJECT_SINGLE_OVER_TPM -> 429 / 200002
        fakeLimiter.quotaHandler = null;
        fakeLimiter.nextDecision = cmd -> new AcquireDecision("REJECT_SINGLE_OVER_TPM", "group_tpm_full", "200002", leaseFrom(cmd));
        MvcResult overTpm = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"huge"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        overTpm.getAsyncResult(5000L);
        mvc.perform(asyncDispatch(overTpm))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.SINGLE_REQUEST_OVER_TPM));

        // 4. REJECT_QUEUE_FULL -> 429 / 200003
        fakeLimiter.nextDecision = cmd -> new AcquireDecision("REJECT_QUEUE_FULL", "group_concurrency_full", "200003", leaseFrom(cmd));
        MvcResult qFull = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"full"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        qFull.getAsyncResult(5000L);
        mvc.perform(asyncDispatch(qFull))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.QUEUE_FULL));
    }

    @Test
    void queuedRequestGrantHandoffIdempotencyAnd410AndTimeoutWorkEndToEnd() throws Exception {
        upstreamHandler.set((ex, reqBody) -> sendJson(ex, 200, """
                {"id":"queued-ok","choices":[{"index":0,"message":{"role":"assistant","content":"after-queue"}}],
                 "usage":{"prompt_tokens":100,"completion_tokens":20,"total_tokens":120}}
                """));
        fakeLimiter.nextDecision = cmd -> new AcquireDecision("ENQUEUED", "group_concurrency_full", null, leaseFrom(cmd));

        ChatAdmissionService service = newAdmissionService(null);
        MockMvc mvc = buildMvc(service);

        // Submit non-stream request -> enters QUEUED
        MvcResult queuedReq = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"wait in line"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        waitUntil(() -> !pendingRequestRegistry.snapshotQueuedRequests().isEmpty(), 3000L);
        PendingRequest pr = pendingRequestRegistry.snapshotQueuedRequests().get(0);
        String reqId = pr.requestId();

        // 1. Bad internal token -> 401
        mvc.perform(post("/internal/ratelimiter/grant")
                        .header("X-Internal-Token", "wrong-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"" + reqId + "\",\"leaseTtlMs\":90000}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.accepted").value(false));

        // 2. Missing requestId -> 410 GONE
        mvc.perform(post("/internal/ratelimiter/grant")
                        .header("X-Internal-Token", TestFixtures.INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"non-existent-id\",\"leaseTtlMs\":90000}"))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.reason").value("request_gone"));

        // 3. Valid grant callback -> 200, promotes lease, starts upstream, finishes as queued_allow
        mvc.perform(post("/internal/ratelimiter/grant")
                        .header("X-Internal-Token", TestFixtures.INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"" + reqId + "\",\"leaseTtlMs\":90000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(true));

        queuedReq.getAsyncResult(5000L);
        mvc.perform(asyncDispatch(queuedReq))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value("queued-ok"));
        waitUntil(() -> !recordedUsageRows.isEmpty(), 3000L);
        assertEquals(1, fakeLimiter.promotedLeases.size());
        assertEquals("queued_allow", recordedUsageRows.get(0).getDisposition());
        assertEquals("group_concurrency_full", recordedUsageRows.get(0).getTriggerCondition());

        // 4. Duplicate grant callback after finish -> 200 duplicate=true via tombstone (never re-runs upstream)
        mvc.perform(post("/internal/ratelimiter/grant")
                        .header("X-Internal-Token", TestFixtures.INTERNAL_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"requestId\":\"" + reqId + "\",\"leaseTtlMs\":90000}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accepted").value(true))
                .andExpect(jsonPath("$.duplicate").value(true));
        assertEquals(1, upstreamRequestCount.get());

        // 5. Queued non-stream timeout -> 429 / 200004 & ALREADY_GRANTED race triggers rollback releaseAndSettle(0)
        configureSnapshot(true, 10L, 1L, 10L, List.of("up-k1"));
        fakeLimiter.cancelHandler = (id, state) -> new CancelResult("ALREADY_GRANTED", "GRANTED");
        fakeLimiter.releaseCalls.clear();
        recordedUsageRows.clear();

        MvcResult timeoutReq = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"will timeout"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        timeoutReq.getAsyncResult(5000L);
        mvc.perform(asyncDispatch(timeoutReq))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.QUEUE_TIMEOUT));

        waitUntil(() -> !recordedUsageRows.isEmpty() && !fakeLimiter.releaseCalls.isEmpty(), 3000L);
        assertEquals(1, fakeLimiter.releaseCalls.size(), "ALREADY_GRANTED cancel race must rollback short lease");
        assertEquals(0L, fakeLimiter.releaseCalls.get(0).actualTokens());
        assertEquals("queue_timeout", recordedUsageRows.get(0).getRejectReason());
        assertEquals(0, recordedUsageRows.get(0).getCostUsd().compareTo(BigDecimal.ZERO));

        // 6. Queued stream timeout -> emits : keepalive then SSE 200004 error frame
        fakeLimiter.cancelHandler = null;
        MvcResult streamTimeoutReq = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"stream timeout"}],"stream":true}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        streamTimeoutReq.getAsyncResult(5000L);
        String streamOut = mvc.perform(asyncDispatch(streamTimeoutReq))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(streamOut.contains(": keepalive"), "Queued SSE must emit keepalive comment: " + streamOut);
        assertTrue(streamOut.contains("\"code\":\"200004\""), "Queued SSE timeout must emit 200004 frame: " + streamOut);
    }

    @Test
    void upstream429ReportsDownscaleWithZeroRetryAndUpstream500MapsTo502() throws Exception {
        ChatAdmissionService service = newAdmissionService(null);
        MockMvc mvc = buildMvc(service);

        // 1. Upstream 429 -> 0 retry, returns 429 / 300001, calls reportUpstream429
        upstreamHandler.set((ex, reqBody) -> sendJson(ex, 429, "{\"error\":{\"message\":\"rate limited\"}}"));
        MvcResult res429 = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"429"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        res429.getAsyncResult(5000L);
        mvc.perform(asyncDispatch(res429))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.UPSTREAM_429));

        waitUntil(() -> !recordedUsageRows.isEmpty(), 3000L);
        assertEquals(1, upstreamRequestCount.get(), "Upstream 429 must never be retried");
        assertEquals(List.of(10L), fakeLimiter.reported429Models);
        assertEquals(1.0, meterRegistry.get("shoebill.upstream.429").tag("model", "gpt-4.1").counter().count());
        assertEquals("upstream_429", recordedUsageRows.get(0).getRejectReason());
        assertEquals(0, recordedUsageRows.get(0).getCostUsd().compareTo(BigDecimal.ZERO));

        // 2. Upstream 500 -> 502 / 300002
        upstreamHandler.set((ex, reqBody) -> sendJson(ex, 500, "{\"error\":{\"message\":\"boom\"}}"));
        MvcResult res500 = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"500"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        res500.getAsyncResult(5000L);
        mvc.perform(asyncDispatch(res500))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.UPSTREAM_ERROR));
        waitUntil(() -> recordedUsageRows.size() >= 2, 3000L);
        assertEquals("upstream_error", recordedUsageRows.get(1).getRejectReason());
    }

    @Test
    void supportsCancelTrueTimeoutReleasesImmediatelyWhileSupportsCancelFalseDetachesUntilFinishOrHardCap()
            throws Exception {
        // Case A: supportsCancel = true, maxExecSeconds = 1, upstream takes 3s -> immediate release + upstream_stopped=1
        configureSnapshot(true, 1L, 5L, 10L, List.of("up-k1"));
        CountDownLatch allowUpstreamFinishA = new CountDownLatch(1);
        upstreamHandler.set((ex, reqBody) -> {
            try {
                allowUpstreamFinishA.await(4, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            sendJson(ex, 200, "{\"id\":\"late\",\"choices\":[{\"message\":{\"content\":\"done\"}}],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":10,\"total_tokens\":20}}");
        });

        ChatAdmissionService serviceA = newAdmissionService(null);
        MockMvc mvcA = buildMvc(serviceA);
        MvcResult resA = mvcA.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"slow cancelable"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        resA.getAsyncResult(4000L);
        mvcA.perform(asyncDispatch(resA))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.EXEC_TIMEOUT));

        waitUntil(() -> !recordedUsageRows.isEmpty(), 2000L);
        assertEquals(1, fakeLimiter.releaseCalls.size(), "supportsCancel=true must release lease immediately");
        assertEquals("exec_timeout", recordedUsageRows.get(0).getDisposition());
        assertEquals(Integer.valueOf(1), recordedUsageRows.get(0).getUpstreamStopped());
        assertEquals(0, recordedUsageRows.get(0).getCostUsd().compareTo(BigDecimal.ZERO));
        allowUpstreamFinishA.countDown();

        // Case B: supportsCancel = false (Detach mode), maxExecSeconds = 1, hardCap = 10, upstream finishes at ~1.8s
        recordedUsageRows.clear();
        fakeLimiter.releaseCalls.clear();
        configureSnapshot(false, 1L, 5L, 10L, List.of("up-k1"));
        CountDownLatch allowUpstreamFinishB = new CountDownLatch(1);
        upstreamHandler.set((ex, reqBody) -> {
            try {
                allowUpstreamFinishB.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            sendJson(ex, 200, """
                    {"id":"detached-complete","choices":[{"message":{"content":"full answer"}}],
                     "usage":{"prompt_tokens":1000,"completion_tokens":500,"total_tokens":1500}}
                    """);
        });

        ChatAdmissionService serviceB = newAdmissionService(null);
        MockMvc mvcB = buildMvc(serviceB);
        MvcResult resB = mvcB.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"detach complete"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        resB.getAsyncResult(4000L);
        mvcB.perform(asyncDispatch(resB))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.EXEC_TIMEOUT));

        // While upstream is still running in detach mode, lease MUST NOT be released and usage record MUST NOT be written
        Thread.sleep(250L);
        assertEquals(0, fakeLimiter.releaseCalls.size(), "Detach mode must hold lease until upstream finishes");
        assertEquals(0, recordedUsageRows.size(), "Detach mode must not write usage record before upstream finishes");

        // Now let upstream complete naturally
        allowUpstreamFinishB.countDown();
        waitUntil(() -> !recordedUsageRows.isEmpty(), 3000L);
        assertEquals(1, fakeLimiter.releaseCalls.size());
        assertEquals(1500L, fakeLimiter.releaseCalls.get(0).actualTokens());
        assertEquals(1, recordedUsageRows.size());
        assertEquals("exec_timeout", recordedUsageRows.get(0).getDisposition());
        assertEquals(Integer.valueOf(0), recordedUsageRows.get(0).getUpstreamStopped());
        assertTrue(recordedUsageRows.get(0).getCostUsd().compareTo(BigDecimal.ZERO) > 0);

        // Case C: supportsCancel = false Detach hits nonCancellableHardCapSeconds = 1 -> forced stop & upstream_stopped=1
        recordedUsageRows.clear();
        fakeLimiter.releaseCalls.clear();
        configureSnapshot(false, 1L, 5L, 1L, List.of("up-k1"));
        CountDownLatch blockForever = new CountDownLatch(1);
        upstreamHandler.set((ex, reqBody) -> {
            try {
                blockForever.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
            sendJson(ex, 200, "{}");
        });

        ChatAdmissionService serviceC = newAdmissionService(null);
        MockMvc mvcC = buildMvc(serviceC);
        MvcResult resC = mvcC.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"gpt-4.1","messages":[{"role":"user","content":"detach hardcap"}],"stream":false}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        resC.getAsyncResult(4000L);
        mvcC.perform(asyncDispatch(resC))
                .andExpect(status().isGatewayTimeout())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.EXEC_TIMEOUT));

        waitUntil(() -> !recordedUsageRows.isEmpty(), 4000L);
        assertEquals(1, fakeLimiter.releaseCalls.size());
        assertEquals(Integer.valueOf(1), recordedUsageRows.get(0).getUpstreamStopped());
        blockForever.countDown();
    }

    @Test
    void concurrentTerminalRaceAndAdmissionExecutorSaturationEnforceSingleRecordAndFailClosed() throws Exception {
        // 1. Admission executor saturated -> immediate 503 / 500001
        ExecutorService rejectingExecutor = mock(ExecutorService.class);
        org.mockito.Mockito.doThrow(new RejectedExecutionException("queue full"))
                .when(rejectingExecutor).execute(org.mockito.ArgumentMatchers.any());
        ChatAdmissionService saturatedService = newAdmissionService(rejectingExecutor);
        JsonNode body = objectMapper.readTree("{\"model\":\"gpt-4.1\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}]}");
        ChatAdmissionService.PrecheckedContext ctx = saturatedService.precheckIdentityAndModel(
                "Bearer " + TestFixtures.ACTIVE_API_KEY, "gpt-4.1", null);
        DeferredResult<ResponseEntity<String>> deferred = saturatedService.submitNonStreamAdmission(ctx, body);
        assertNotNull(deferred.getResult());
        @SuppressWarnings("unchecked")
        ResponseEntity<String> resp = (ResponseEntity<String>) deferred.getResult();
        assertEquals(503, resp.getStatusCode().value());
        assertTrue(resp.getBody().contains("\"code\":\"500001\""));
        assertEquals("dependency_unavailable", recordedUsageRows.get(0).getRejectReason());

        // 2. Concurrent terminal race on ChatStreamSession -> strictly 1 usage_record & 1 releaseAndSettle
        recordedUsageRows.clear();
        fakeLimiter.releaseCalls.clear();
        GatewayConfigSnapshot snap = snapshotStore.get();
        PendingRequest pr = new PendingRequest(
                "race-req-1", false, System.currentTimeMillis(), System.currentTimeMillis() + 60_000L,
                new LeaseHandle("race-req-1", 101L, 1L, 10L, 500L, 70_000L),
                "q:1:10:101", null, new DeferredResult<>(0L), null
        );
        pr.forceRunningDirect();
        ChatStreamSession session = new ChatStreamSession(
                pr, snap, snap.byKeyHash().values().iterator().next(), snap.byUserId().get(101L),
                snap.byModelId().get(10L), snap.findGroupModel(1L, 10L), "gw-test-1",
                Map.of("model", "gpt-4.1"), null, 100L, false,
                System.currentTimeMillis(), java.time.LocalDateTime.now(), 0L, null,
                httpClient, new UpstreamRequestFactory(objectMapper),
                upstreamIoExecutor, streamWriterExecutor, quotaSyncExecutor, scheduler,
                fakeLimiter, new TokenEstimator(TestFixtures.defaultProperties()),
                quotaSyncProducer, usageRecordWriter, reporter, pendingRequestRegistry, objectMapper
        );

        CountDownLatch startGate = new CountDownLatch(1);
        CountDownLatch doneGate = new CountDownLatch(3);
        admissionExecutor.execute(() -> {
            awaitQuietly(startGate);
            session.cancelByCallerOrTimeout(true);
            doneGate.countDown();
        });
        admissionExecutor.execute(() -> {
            awaitQuietly(startGate);
            session.cancelByCallerOrTimeout(false);
            doneGate.countDown();
        });
        admissionExecutor.execute(() -> {
            awaitQuietly(startGate);
            session.onUpstreamStreamComplete();
            doneGate.countDown();
        });
        startGate.countDown();
        assertTrue(doneGate.await(3, TimeUnit.SECONDS));

        assertEquals(1, recordedUsageRows.size(), "Concurrent terminal events must produce strictly 1 usage record");
        assertEquals(1, fakeLimiter.releaseCalls.size(), "Concurrent terminal events must call releaseAndSettle once");
    }

    @Test
    void grantArrivingBeforeEnqueuedCallbackRegistrationStillStartsUpstreamAndReleasesLease() throws Exception {
        upstreamHandler.set((ex, body) -> sendJson(ex, 200, """
                {"id":"chatcmpl-race","object":"chat.completion","choices":[{"index":0,"message":{"role":"assistant","content":"GRANT_BEFORE_CB_OK"}}],"usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}
                """));

        ChatAdmissionService service = newAdmissionService(admissionExecutor);
        InternalGrantController grantController = new InternalGrantController(
                TestFixtures.defaultProperties(), pendingRequestRegistry, fakeLimiter, admissionExecutor
        );

        // Simulate RocketMQ consumer calling /internal/ratelimiter/grant BEFORE acquireOrEnqueueWithPublish returns ENQUEUED
        fakeLimiter.nextDecision = cmd -> {
            ResponseEntity<Map<String, Object>> grantResp = grantController.acceptGrant(
                    TestFixtures.INTERNAL_TOKEN,
                    new InternalGrantController.GrantRequest(cmd.requestId(), 90_000L)
            );
            assertEquals(200, grantResp.getStatusCode().value());
            return new AcquireDecision("ENQUEUED", "group_rpm_full", null, leaseFrom(cmd));
        };

        MockMvc mvc = buildMvc(service);
        MvcResult asyncRes = mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"model\":\"gpt-4.1\",\"messages\":[{\"role\":\"user\",\"content\":\"hi\"}],\"stream\":false}"))
                .andExpect(request().asyncStarted())
                .andReturn();
        asyncRes.getAsyncResult(5_000L);
        mvc.perform(asyncDispatch(asyncRes))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.choices[0].message.content").value("GRANT_BEFORE_CB_OK"));

        waitUntil(() -> !recordedUsageRows.isEmpty() && !fakeLimiter.releaseCalls.isEmpty(), 3000L);
        assertEquals(1, recordedUsageRows.size());
        assertEquals("queued_allow", recordedUsageRows.get(0).getDisposition());
        assertEquals("group_rpm_full", recordedUsageRows.get(0).getTriggerCondition());
        assertEquals(1, fakeLimiter.releaseCalls.size());
    }

    private static void sendJson(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static void writeSse(OutputStream os, String data) throws IOException {
        os.write(("data: " + data + "\n\n").getBytes(StandardCharsets.UTF_8));
        os.flush();
    }

    private static LeaseHandle leaseFrom(AcquireCommand cmd) {
        return new LeaseHandle(cmd.requestId(), cmd.userId(), cmd.groupId(), cmd.modelId(), cmd.estTokens(), cmd.groupTpm());
    }

    private static void waitUntil(java.util.function.BooleanSupplier cond, long timeoutMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (cond.getAsBoolean()) {
                return;
            }
            Thread.sleep(20L);
        }
        assertTrue(cond.getAsBoolean(), "Condition not satisfied within " + timeoutMs + "ms");
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException ignored) {
        }
    }

    static final class RecordingRateLimiterFacade implements RateLimiterFacade {
        volatile Function<AcquireCommand, AcquireDecision> nextDecision;
        volatile Function<QuotaCommand, QuotaResult> quotaHandler;
        volatile java.util.function.BiFunction<String, String, CancelResult> cancelHandler;

        final List<ReleaseCall> releaseCalls = Collections.synchronizedList(new ArrayList<>());
        final List<CancelCall> cancelCalls = Collections.synchronizedList(new ArrayList<>());
        final List<LeaseHandle> promotedLeases = Collections.synchronizedList(new ArrayList<>());
        final List<Long> reported429Models = Collections.synchronizedList(new ArrayList<>());
        final List<QuotaCommand> quotaCalls = Collections.synchronizedList(new ArrayList<>());

        @Override
        public AcquireDecision acquireOrEnqueue(AcquireCommand command) {
            Function<AcquireCommand, AcquireDecision> fn = nextDecision;
            if (fn != null) {
                return fn.apply(command);
            }
            return new AcquireDecision("DIRECT_GRANTED", "none", null, leaseFrom(command));
        }

        @Override
        public AcquireDecision acquireOrEnqueueWithPublish(AcquireCommand command, String modelCode, String groupName) {
            return acquireOrEnqueue(command);
        }

        @Override
        public CancelResult cancelTicket(String requestId, String targetState) {
            cancelCalls.add(new CancelCall(requestId, targetState));
            if (cancelHandler != null) {
                return cancelHandler.apply(requestId, targetState);
            }
            return new CancelResult("CANCELLED_IN_QUEUE", targetState);
        }

        @Override
        public void releaseAndSettle(LeaseHandle lease, long actualTokens) {
            releaseCalls.add(new ReleaseCall(lease.requestId(), actualTokens));
        }

        @Override
        public void promoteToFormalLease(LeaseHandle lease) {
            promotedLeases.add(lease);
        }

        @Override
        public int renewLeases(List<LeaseHandle> activeLeases) {
            return activeLeases == null ? 0 : activeLeases.size();
        }

        @Override
        public BigDecimal reportUpstream429(long modelId) {
            reported429Models.add(modelId);
            return new BigDecimal("0.800000");
        }

        @Override
        public QuotaResult quota(QuotaCommand command) {
            quotaCalls.add(command);
            if (quotaHandler != null) {
                return quotaHandler.apply(command);
            }
            long usedAfter = command.initUsedMicro() + command.deltaMicro();
            long remaining = command.quotaLimitMicro() == -1L ? -1L : Math.max(0L, command.quotaLimitMicro() - usedAfter);
            return new QuotaResult(true, command.quotaLimitMicro(), usedAfter, remaining,
                    command.initWindowStartMs(), command.initWindowStartMs() + command.periodMs());
        }

        @Override
        public void shutdown(Duration timeout) {
        }
    }
}
