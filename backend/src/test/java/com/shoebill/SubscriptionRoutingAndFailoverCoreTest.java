package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.web.BizException;
import com.shoebill.consumption.api.UserQuotaApi;
import com.shoebill.consumption.dto.UserQuotaCheckResult;
import com.shoebill.consumption.dto.UserQuotaReserveResult;
import com.shoebill.identity.dto.AuthenticatedPrincipal;
import com.shoebill.inference.internal.service.ChatStreamSession;
import com.shoebill.inference.internal.service.InferenceAffinityStore;
import com.shoebill.inference.internal.service.InferenceFinalizationService;
import com.shoebill.inference.internal.service.InferenceRouter;
import com.shoebill.inference.internal.service.InferenceRouter.RoutedSelection;
import com.shoebill.inference.internal.service.PendingRequest;
import com.shoebill.inference.internal.service.PendingRequest.LocalState;
import com.shoebill.inference.internal.service.PendingRequestRegistry;
import com.shoebill.inference.internal.service.TokenEstimator;
import com.shoebill.ratelimiter.dto.AcquireCommand;
import com.shoebill.ratelimiter.dto.AcquireDecision;
import com.shoebill.ratelimiter.dto.LeaseHandle;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.settings.dto.GatewaySettingsSnapshot;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.dto.AcquiredResourceHandle;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.api.SupplierInvocationApi;
import com.shoebill.supplier.api.SupplierInvocationApi.SupplierInvocation;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.api.SupplierPoolApi;
import com.shoebill.supplier.dto.SupplierRequest;
import com.shoebill.supplier.dto.SupplierResponse;
import com.shoebill.supplier.dto.SupplierResponse.ErrorCategory;
import com.shoebill.supplier.dto.SupplierResponse.ImpactScope;
import com.shoebill.supplier.dto.SupplierResponse.Terminal;
import com.shoebill.supplier.dto.SupplierResponse.TerminalStatus;
import com.shoebill.supplier.dto.SupplierResponse.Usage;
import com.shoebill.supplier.dto.UpstreamAccountCandidate;
import com.shoebill.supplier.dto.UpstreamProtocol;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import com.shoebill.supplier.internal.extension.OpenAiChatProtocolExt;
import com.shoebill.supplier.internal.extension.SupplierErrorClassifier;
import java.math.BigDecimal;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

class SubscriptionRoutingAndFailoverCoreTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private SettingsApi settingsApi;
    private SupplierCatalogApi catalogApi;
    private SupplierPoolApi poolApi;
    private SupplierInvocationApi invocationApi;
    private ResourceGroupApi groupApi;
    private UserQuotaApi userQuotaApi;
    private RateLimiterFacade rateLimiterFacade;
    private InferenceFinalizationService finalizationService;
    private ShoebillReporter reporter;
    private ExecutorService executor;
    private ScheduledExecutorService scheduler;

    @BeforeEach
    void setUp() {
        settingsApi = mock(SettingsApi.class);
        catalogApi = mock(SupplierCatalogApi.class);
        poolApi = mock(SupplierPoolApi.class);
        invocationApi = mock(SupplierInvocationApi.class);
        groupApi = mock(ResourceGroupApi.class);
        userQuotaApi = mock(UserQuotaApi.class);
        rateLimiterFacade = mock(RateLimiterFacade.class);
        finalizationService = mock(InferenceFinalizationService.class);
        reporter = mock(ShoebillReporter.class);
        executor = Executors.newFixedThreadPool(4);
        scheduler = Executors.newScheduledThreadPool(2);

        when(settingsApi.current()).thenReturn(new GatewaySettingsSnapshot(
                new BigDecimal("500"), "", "", 600L, 60L, 100L, 600L, 10L,
                3, 300L, 60L, 3, 30L, Map.of(), "fp", 1L
        ));
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        scheduler.shutdownNow();
    }

    @Test
    void dualScopeRoutingExcludesUnauthorizedSupplierAndRespectsExplicitBound() {
        InferenceAffinityStore affinity = new InferenceAffinityStore(settingsApi);
        InferenceRouter router = new InferenceRouter(catalogApi, poolApi, groupApi, userQuotaApi, affinity);

        SupplierModelView modelA = model(10L, "sup_a/gpt-4o", "gpt-4o", 1L, "sup_a", 100);
        SupplierModelView modelB = model(11L, "sup_b/gpt-4o", "gpt-4o", 2L, "sup_b", 200);
        SupplierModelView modelC = model(12L, "sup_c/gpt-4o", "gpt-4o", 3L, "sup_c", 50);

        when(catalogApi.findBySupplierModelCode("sup_a/gpt-4o")).thenReturn(Optional.of(modelA));
        when(catalogApi.findByModelCode("gpt-4o")).thenReturn(List.of(modelA, modelB, modelC));

        when(groupApi.getGroupModelPolicy(1L, 10L)).thenReturn(Optional.of(policy(1L, 10L, "gpt-4o")));
        when(groupApi.getGroupModelPolicy(1L, 11L)).thenReturn(Optional.of(policy(1L, 11L, "gpt-4o")));
        when(groupApi.getGroupModelPolicy(1L, 12L)).thenReturn(Optional.empty());

        when(poolApi.getCandidates(eq(10L), any())).thenReturn(List.of());
        when(poolApi.getCandidates(eq(11L), any())).thenReturn(List.of(
                new UpstreamAccountCandidate(201L, "acc_b1", "b1", 2L, "sup_b", BillingMode.PAY_AS_YOU_GO,
                        AuthType.API_KEY, UpstreamProtocol.OPENAI_CHAT, "sup_b", 100, 100, null, AccountHealthStatus.AVAILABLE, 0L)
        ));
        when(poolApi.estimateUserCostUsd(anyLong(), anyLong(), anyLong())).thenReturn(new BigDecimal("0.01"));
        when(userQuotaApi.precheck(anyLong(), any())).thenReturn(
                new UserQuotaCheckResult(true, new BigDecimal("1.00"), null, false));

        BizException ex = assertThrows(BizException.class, () ->
                router.selectCandidate(101L, 1L, "sup_a/gpt-4o", "sid:1", 100L, 100L, Set.of(), false));
        assertEquals(GatewayErrorCodes.NO_AVAILABLE_UPSTREAM, ex.getCode());
        assertEquals(503, ex.getHttpStatus());

        RoutedSelection autoSel = router.selectCandidate(
                101L, 1L, "gpt-4o", "sid:1", 100L, 100L, Set.of(), false);
        assertEquals(InferenceRouter.SCOPE_AUTO, autoSel.schedulingScope());
        assertEquals(11L, autoSel.model().id());
        assertEquals("acc_b1", autoSel.account().accountCode());
        verify(poolApi, never()).getCandidates(eq(12L), any());
    }

    @Test
    void protocolExtAndErrorClassifierDistinguishFramesAnd429Scopes() {
        OpenAiChatProtocolExt ext = new OpenAiChatProtocolExt(mapper);
        UpstreamParseState state = new UpstreamParseState("att_1", 10L);
        assertTrue(ext.parseStreamEvent("", "{\"choices\":[{\"delta\":{}}]}", state).isEmpty());
        assertTrue(ext.parseStreamEvent("", "{\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}", state).isEmpty());
        assertFalse(ext.parseStreamEvent("", "{\"choices\":[{\"delta\":{\"content\":\"hi\"}}]}", state).isEmpty());
        assertFalse(ext.parseStreamEvent("", "{\"choices\":[{\"delta\":{\"reasoning_content\":\"think\"}}]}", state).isEmpty());
        assertTrue(ext.parseStreamEvent("", "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0}]}}]}", state).isEmpty());
        assertFalse(ext.parseStreamEvent("", "{\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\",\"function\":{\"name\":\"get_weather\",\"arguments\":\"\"}}]}}]}", state).isEmpty());

        var acct429 = SupplierErrorClassifier.classifyHttp(
                429,
                HttpHeaders.of(Map.of("X-RateLimit-Scope", List.of("account"), "Retry-After", List.of("45")), (k, v) -> true),
                "{\"error\":{\"code\":\"account_rate_limit\"}}"
        );
        assertTrue(acct429.failoverEligiblePreFirstOutput());
        assertEquals(ErrorCategory.ACCOUNT_429, acct429.category());
        assertEquals(ImpactScope.ACCOUNT, acct429.scope());
        assertEquals(Duration.ofSeconds(45), acct429.retryAfter());

        var model429 = SupplierErrorClassifier.classifyHttp(
                429,
                HttpHeaders.of(Map.of(), (k, v) -> true),
                "{\"error\":{\"code\":\"rate_limit_exceeded\"}}"
        );
        assertFalse(model429.failoverEligiblePreFirstOutput());
        assertEquals(ErrorCategory.MODEL_429, model429.category());
        assertEquals(ImpactScope.SUPPLIER, model429.scope());
    }

    @Test
    void preFirstTokenAccount429FailsOverWithImmediateExclusionEvenIfGlobalPoolSlow() throws Exception {
        SupplierModelView modelA = model(10L, "sup_a/gpt-4o", "gpt-4o", 1L, "sup_a", 100);
        GroupModelPolicyView gmA = policy(1L, 10L, "gpt-4o");
        UpstreamAccountCandidate acc1 = account(101L, "acc_1", 1L, "sup_a");
        UpstreamAccountCandidate acc2 = account(102L, "acc_2", 1L, "sup_a");

        when(catalogApi.findByModelCode("gpt-4o")).thenReturn(List.of(modelA));
        when(groupApi.getGroupModelPolicy(1L, 10L)).thenReturn(Optional.of(gmA));
        when(poolApi.getCandidates(eq(10L), any())).thenAnswer(inv -> {
            Set<String> excl = inv.getArgument(1);
            return List.of(acc1, acc2).stream().filter(a -> !excl.contains(a.accountCode())).toList();
        });
        when(poolApi.estimateUserCostUsd(anyLong(), anyLong(), anyLong())).thenReturn(new BigDecimal("0.01"));
        when(userQuotaApi.precheck(anyLong(), any())).thenReturn(
                new UserQuotaCheckResult(true, new BigDecimal("1.00"), null, false));
        when(userQuotaApi.reserve(anyLong(), anyString(), any())).thenAnswer(inv ->
                new UserQuotaReserveResult(true, inv.getArgument(1), new BigDecimal("0.99"), null, LocalDateTime.now(), false));
        when(poolApi.acquireResource(anyLong(), anyString(), anyString(), anyLong(), anyLong())).thenAnswer(inv -> {
            String ac = inv.getArgument(1);
            return new AcquiredResourceHandle(true, null, "sres_" + ac, 1L, "sup_a", BillingMode.PAY_AS_YOU_GO,
                    10L, "gpt-4o", "acc_1".equals(ac) ? 101L : 102L, ac, ac, "sup_a", true,
                    new BigDecimal("0.01"), new BigDecimal("0.01"));
        });
        when(rateLimiterFacade.acquireOrEnqueueWithPublish(any(), anyString(), anyString())).thenAnswer(inv -> {
            AcquireCommand cmd = inv.getArgument(0);
            return new AcquireDecision("DIRECT_GRANTED", "none", null,
                    new LeaseHandle(cmd.requestId(), 1001L, 1L, 10L, cmd.estTokens(), 0L));
        });

        when(invocationApi.invoke(any(SupplierRequest.class), any())).thenAnswer(inv -> {
            SupplierRequest req = inv.getArgument(0);
            Consumer<SupplierResponse> sink = inv.getArgument(1);
            CompletableFuture<Terminal> done = new CompletableFuture<>();
            executor.execute(() -> {
                if ("acc_1".equals(req.accountCode())) {
                    Terminal t = new Terminal(req.attemptId(), TerminalStatus.FAILED, null, true, false,
                            ErrorCategory.ACCOUNT_429, ImpactScope.ACCOUNT, Duration.ofSeconds(30), 429, null, "rate limit");
                    sink.accept(new SupplierResponse.Started(req.attemptId()));
                    sink.accept(t);
                    done.complete(t);
                } else {
                    Usage u = new Usage(req.attemptId(), 10L, 0L, 5L, 0L, true);
                    Terminal t = new Terminal(req.attemptId(), TerminalStatus.COMPLETED, u, true, true,
                            ErrorCategory.NONE, ImpactScope.REQUEST, null, 200, "stop", null);
                    sink.accept(new SupplierResponse.Started(req.attemptId()));
                    sink.accept(new SupplierResponse.FirstValidOutput(req.attemptId()));
                    sink.accept(new SupplierResponse.TextDelta(req.attemptId(), "hello"));
                    sink.accept(u);
                    sink.accept(t);
                    done.complete(t);
                }
            });
            return noopInvocation(done);
        });

        InferenceAffinityStore affinity = new InferenceAffinityStore(settingsApi);
        InferenceRouter router = new InferenceRouter(catalogApi, poolApi, groupApi, userQuotaApi, affinity);
        PendingRequestRegistry registry = new PendingRequestRegistry();
        RoutedSelection sel1 = new RoutedSelection(InferenceRouter.SCOPE_AUTO, modelA, gmA, acc1, 10L, 100L, 110L);
        LeaseHandle lease1 = new LeaseHandle("req-1", 1001L, 1L, 10L, 110L, 0L);
        PendingRequest pr = new PendingRequest("req-1", "q_1_10_1001", lease1, sel1,
                System.currentTimeMillis(), System.currentTimeMillis() + 60_000L, LocalState.RUNNING);
        registry.register(pr);

        DeferredResult<ResponseEntity<Object>> deferred = new DeferredResult<>(5_000L);
        ShoebillProperties props = TestFixtures.defaultProperties();
        ChatStreamSession session = new ChatStreamSession(
                "req-1",
                new AuthenticatedPrincipal(201L, "key_201", "sb-sk", "active", 1001L, "usr_1", "alice", "active"),
                "gpt-4o", "sid:1", null, mapper.readTree("{\"model\":\"gpt-4o\"}"), "{\"model\":\"gpt-4o\"}",
                false, false, 0L, "none", pr,
                rateLimiterFacade, registry, poolApi, invocationApi, userQuotaApi, router, affinity,
                finalizationService, new TokenEstimator(props), settingsApi, reporter, props, mapper,
                executor, executor, scheduler, null, deferred
        );
        pr.attachSession(session);
        session.startInitialAttempt();

        long waitEnd = System.currentTimeMillis() + 5_000L;
        while (deferred.getResult() == null && System.currentTimeMillis() < waitEnd) {
            Thread.sleep(20L);
        }
        assertNotNull(deferred.getResult());
        @SuppressWarnings("unchecked")
        ResponseEntity<Object> entity = (ResponseEntity<Object>) deferred.getResult();
        assertEquals(200, entity.getStatusCode().value());

        verify(rateLimiterFacade, never()).reportUpstream429(anyLong());
        verify(finalizationService, times(1)).finalizeAndPublish(argThat(p ->
                p.success() && p.attempts().size() == 2
                        && "acc_1".equals(p.attempts().get(0).accountCode())
                        && "FAILED_PRE_FIRST_TOKEN".equals(p.attempts().get(0).status())
                        && "acc_2".equals(p.attempts().get(1).accountCode())
                        && "SUCCEEDED".equals(p.attempts().get(1).status())));
    }

    @Test
    void postFirstTokenStreamAbortNeverFailsOverEvenWhenCandidatesRemain() throws Exception {
        SupplierModelView modelA = model(10L, "sup_a/gpt-4o", "gpt-4o", 1L, "sup_a", 100);
        GroupModelPolicyView gmA = policy(1L, 10L, "gpt-4o");
        UpstreamAccountCandidate acc1 = account(101L, "acc_1", 1L, "sup_a");

        when(userQuotaApi.reserve(anyLong(), anyString(), any())).thenReturn(
                new UserQuotaReserveResult(true, "ures_1", BigDecimal.ONE, null, LocalDateTime.now(), false));
        when(poolApi.acquireResource(anyLong(), anyString(), anyString(), anyLong(), anyLong())).thenReturn(
                new AcquiredResourceHandle(true, null, "sres_1", 1L, "sup_a", BillingMode.PAY_AS_YOU_GO,
                        10L, "gpt-4o", 101L, "acc_1", "acc_1", "sup_a", true, BigDecimal.ONE, BigDecimal.ONE));

        AtomicInteger upstreamCalls = new AtomicInteger(0);
        when(invocationApi.invoke(any(SupplierRequest.class), any())).thenAnswer(inv -> {
            upstreamCalls.incrementAndGet();
            SupplierRequest req = inv.getArgument(0);
            Consumer<SupplierResponse> sink = inv.getArgument(1);
            CompletableFuture<Terminal> done = new CompletableFuture<>();
            executor.execute(() -> {
                sink.accept(new SupplierResponse.Started(req.attemptId()));
                sink.accept(new SupplierResponse.FirstValidOutput(req.attemptId()));
                sink.accept(new SupplierResponse.ReasoningDelta(req.attemptId(), "first"));
                Terminal t = new Terminal(req.attemptId(), TerminalStatus.FAILED, null, true, true,
                        ErrorCategory.TRANSPORT_ERROR, ImpactScope.ACCOUNT, null, 0, null, "Connection reset");
                sink.accept(t);
                done.complete(t);
            });
            return noopInvocation(done);
        });

        InferenceAffinityStore affinity = new InferenceAffinityStore(settingsApi);
        InferenceRouter router = new InferenceRouter(catalogApi, poolApi, groupApi, userQuotaApi, affinity);
        PendingRequestRegistry registry = new PendingRequestRegistry();
        RoutedSelection sel1 = new RoutedSelection(InferenceRouter.SCOPE_AUTO, modelA, gmA, acc1, 10L, 100L, 110L);
        LeaseHandle lease1 = new LeaseHandle("req-post-1", 1001L, 1L, 10L, 110L, 0L);
        PendingRequest pr = new PendingRequest("req-post-1", "q_1_10_1001", lease1, sel1,
                System.currentTimeMillis(), System.currentTimeMillis() + 60_000L, LocalState.RUNNING);
        registry.register(pr);

        ShoebillProperties props = TestFixtures.defaultProperties();
        ChatStreamSession session = new ChatStreamSession(
                "req-post-1",
                new AuthenticatedPrincipal(201L, "key_201", "sb-sk", "active", 1001L, "usr_1", "alice", "active"),
                "gpt-4o", "sid:1", null, mapper.readTree("{\"model\":\"gpt-4o\",\"stream\":true}"),
                "{\"model\":\"gpt-4o\",\"stream\":true}",
                true, false, 0L, "none", pr,
                rateLimiterFacade, registry, poolApi, invocationApi, userQuotaApi, router, affinity,
                finalizationService, new TokenEstimator(props), settingsApi, reporter, props, mapper,
                executor, executor, scheduler, new SseEmitter(5_000L), null
        );
        pr.attachSession(session);
        session.startInitialAttempt();

        long deadline = System.currentTimeMillis() + 5_000L;
        while (!registry.isRecentlyFinished("req-post-1") && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
        assertTrue(registry.isRecentlyFinished("req-post-1"));
        assertEquals(1, upstreamCalls.get(), "Must NEVER call upstream a second time after first valid token!");
        verify(finalizationService, times(1)).finalizeAndPublish(argThat(p ->
                !p.success() && p.attempts().size() == 1
                        && p.attempts().get(0).firstTokenReceived()
                        && !p.attempts().get(0).feeKnown()
                        && "FAILED_POST_FIRST_TOKEN".equals(p.attempts().get(0).status())));
    }

    @Test
    void nonStreamAbortAfterFirstValidOutputNeverFailsOver() throws Exception {
        SupplierModelView modelA = model(10L, "sup_a/gpt-4o", "gpt-4o", 1L, "sup_a", 100);
        GroupModelPolicyView gmA = policy(1L, 10L, "gpt-4o");
        UpstreamAccountCandidate acc1 = account(101L, "acc_1", 1L, "sup_a");
        UpstreamAccountCandidate acc2 = account(102L, "acc_2", 1L, "sup_a");

        when(catalogApi.findByModelCode("gpt-4o")).thenReturn(List.of(modelA));
        when(groupApi.getGroupModelPolicy(1L, 10L)).thenReturn(Optional.of(gmA));
        when(poolApi.getCandidates(eq(10L), any())).thenReturn(List.of(acc2));
        when(userQuotaApi.reserve(anyLong(), anyString(), any())).thenReturn(
                new UserQuotaReserveResult(true, "ures_ns", BigDecimal.ONE, null, LocalDateTime.now(), false));
        when(poolApi.acquireResource(anyLong(), anyString(), anyString(), anyLong(), anyLong())).thenReturn(
                new AcquiredResourceHandle(true, null, "sres_ns", 1L, "sup_a", BillingMode.PAY_AS_YOU_GO,
                        10L, "gpt-4o", 101L, "acc_1", "acc_1", "sup_a", true, BigDecimal.ONE, BigDecimal.ONE));

        AtomicInteger upstreamCalls = new AtomicInteger(0);
        when(invocationApi.invoke(any(SupplierRequest.class), any())).thenAnswer(inv -> {
            upstreamCalls.incrementAndGet();
            SupplierRequest req = inv.getArgument(0);
            Consumer<SupplierResponse> sink = inv.getArgument(1);
            CompletableFuture<Terminal> done = new CompletableFuture<>();
            executor.execute(() -> {
                sink.accept(new SupplierResponse.Started(req.attemptId()));
                sink.accept(new SupplierResponse.FirstValidOutput(req.attemptId()));
                sink.accept(new SupplierResponse.TextDelta(req.attemptId(), "partial"));
                Terminal t = new Terminal(req.attemptId(), TerminalStatus.FAILED, null, true, true,
                        ErrorCategory.TRANSPORT_ERROR, ImpactScope.ACCOUNT, null, 0, null, "Disconnected mid-aggregation");
                sink.accept(t);
                done.complete(t);
            });
            return noopInvocation(done);
        });

        InferenceAffinityStore affinity = new InferenceAffinityStore(settingsApi);
        InferenceRouter router = new InferenceRouter(catalogApi, poolApi, groupApi, userQuotaApi, affinity);
        PendingRequestRegistry registry = new PendingRequestRegistry();
        RoutedSelection sel1 = new RoutedSelection(InferenceRouter.SCOPE_AUTO, modelA, gmA, acc1, 10L, 100L, 110L);
        LeaseHandle lease1 = new LeaseHandle("req-ns-1", 1001L, 1L, 10L, 110L, 0L);
        PendingRequest pr = new PendingRequest("req-ns-1", "q_1_10_1001", lease1, sel1,
                System.currentTimeMillis(), System.currentTimeMillis() + 60_000L, LocalState.RUNNING);
        registry.register(pr);

        DeferredResult<ResponseEntity<Object>> deferred = new DeferredResult<>(5_000L);
        ShoebillProperties props = TestFixtures.defaultProperties();
        ChatStreamSession session = new ChatStreamSession(
                "req-ns-1",
                new AuthenticatedPrincipal(201L, "key_201", "sb-sk", "active", 1001L, "usr_1", "alice", "active"),
                "gpt-4o", "sid:1", null, mapper.readTree("{\"model\":\"gpt-4o\"}"), "{\"model\":\"gpt-4o\"}",
                false, false, 0L, "none", pr,
                rateLimiterFacade, registry, poolApi, invocationApi, userQuotaApi, router, affinity,
                finalizationService, new TokenEstimator(props), settingsApi, reporter, props, mapper,
                executor, executor, scheduler, null, deferred
        );
        pr.attachSession(session);
        session.startInitialAttempt();

        long waitEnd = System.currentTimeMillis() + 5_000L;
        while (deferred.getResult() == null && System.currentTimeMillis() < waitEnd) {
            Thread.sleep(20L);
        }
        assertNotNull(deferred.getResult());
        assertEquals(1, upstreamCalls.get(), "Non-stream aggregation failure after FirstValidOutput must NEVER retry!");
        verify(finalizationService, times(1)).finalizeAndPublish(argThat(p ->
                !p.success() && p.attempts().size() == 1
                        && p.attempts().get(0).firstTokenReceived()
                        && "FAILED_POST_FIRST_TOKEN".equals(p.attempts().get(0).status())));
    }

    private static SupplierInvocation noopInvocation(CompletableFuture<Terminal> done) {
        return new SupplierInvocation() {
            @Override
            public void cancel() {}

            @Override
            public CompletableFuture<Terminal> done() {
                return done;
            }
        };
    }

    private static SupplierModelView model(long id, String smCode, String mCode, long provId, String supCode, int prio) {
        return new SupplierModelView(id, smCode, mCode, provId, supCode, supCode,
                BillingMode.PAY_AS_YOU_GO, AuthType.API_KEY, UpstreamProtocol.OPENAI_CHAT, mCode, true, prio,
                20L, 600L, 100_000L, 1000L, 600L, 5L, 60L,
                BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE, "active");
    }

    private static GroupModelPolicyView policy(long gid, long mid, String mCode) {
        return new GroupModelPolicyView(1000L + mid, gid, "grp", "grp", mid, mCode,
                new BigDecimal("100"), 10L, 100L, 20L, 600L, 100_000L);
    }

    private static UpstreamAccountCandidate account(long id, String code, long provId, String supCode) {
        return new UpstreamAccountCandidate(id, code, code, provId, supCode, BillingMode.PAY_AS_YOU_GO,
                AuthType.API_KEY, UpstreamProtocol.OPENAI_CHAT, supCode, 100, 100, null, AccountHealthStatus.AVAILABLE, 0L);
    }
}
