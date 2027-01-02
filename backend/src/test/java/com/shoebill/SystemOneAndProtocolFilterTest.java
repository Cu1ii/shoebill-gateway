package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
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
import com.shoebill.inference.internal.service.SystemOneRequestValidator;
import com.shoebill.inference.internal.service.TokenEstimator;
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
import com.shoebill.supplier.dto.ClientProtocol;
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
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamInvokeContext;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamParseState;
import com.shoebill.supplier.internal.extension.SystemOneProtocolExt;
import com.shoebill.supplier.internal.service.SupplierReadRepository.ProviderRecord;
import java.math.BigDecimal;
import java.net.http.HttpRequest;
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
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.web.context.request.async.DeferredResult;

class SystemOneAndProtocolFilterTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void routerFiltersCandidatesBidirectionallyByClientProtocol() {
        SettingsApi settingsApi = mock(SettingsApi.class);
        when(settingsApi.current()).thenReturn(new GatewaySettingsSnapshot(
                new BigDecimal("500"), "", "", 600L, 60L, 100L, 600L, 10L,
                3, 300L, 60L, 3, 30L, Map.of(), "fp", 1L
        ));
        SupplierCatalogApi catalogApi = mock(SupplierCatalogApi.class);
        SupplierPoolApi poolApi = mock(SupplierPoolApi.class);
        ResourceGroupApi groupApi = mock(ResourceGroupApi.class);
        UserQuotaApi quotaApi = mock(UserQuotaApi.class);
        InferenceRouter router = new InferenceRouter(
                catalogApi, poolApi, groupApi, quotaApi, new InferenceAffinityStore(settingsApi));

        SupplierModelView chatModel = new SupplierModelView(10L, "sup_oa/mixed", "mixed", 1L, "sup_oa", "OA",
                BillingMode.PAY_AS_YOU_GO, AuthType.API_KEY, UpstreamProtocol.OPENAI_CHAT, "gpt-4o", true, 100,
                10L, 600L, 100_000L, 512L, 60L, 5L, 30L, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE, "active");
        SupplierModelView jevModel = new SupplierModelView(11L, "sup_jev/mixed", "mixed", 2L, "sup_jev", "Jev",
                BillingMode.PAY_AS_YOU_GO, AuthType.API_KEY, UpstreamProtocol.SYSTEM_ONE, "jev-latest", true, 200,
                10L, 600L, 100_000L, 512L, 60L, 5L, 30L, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE, "active");
        GroupModelPolicyView gmChat = new GroupModelPolicyView(1L, 1L, "g", "g", 10L, "mixed",
                new BigDecimal("100"), 5L, 60L, 10L, 60L, 100_000L);
        GroupModelPolicyView gmJev = new GroupModelPolicyView(2L, 1L, "g", "g", 11L, "mixed",
                new BigDecimal("100"), 5L, 60L, 10L, 60L, 100_000L);

        when(catalogApi.findByModelCode("mixed")).thenReturn(List.of(chatModel, jevModel));
        when(catalogApi.findBySupplierModelCode("sup_oa/mixed")).thenReturn(Optional.of(chatModel));
        when(groupApi.getGroupModelPolicy(1L, 10L)).thenReturn(Optional.of(gmChat));
        when(groupApi.getGroupModelPolicy(1L, 11L)).thenReturn(Optional.of(gmJev));
        when(poolApi.getCandidates(eq(10L), any())).thenReturn(List.of(
                new UpstreamAccountCandidate(101L, "acc_oa", "oa", 1L, "sup_oa", BillingMode.PAY_AS_YOU_GO,
                        AuthType.API_KEY, UpstreamProtocol.OPENAI_CHAT, "sup_oa", 100, 100, null, AccountHealthStatus.AVAILABLE, 0L)));
        when(poolApi.getCandidates(eq(11L), any())).thenReturn(List.of(
                new UpstreamAccountCandidate(201L, "acc_jev", "jev", 2L, "sup_jev", BillingMode.PAY_AS_YOU_GO,
                        AuthType.API_KEY, UpstreamProtocol.SYSTEM_ONE, "sup_jev", 100, 100, null, AccountHealthStatus.AVAILABLE, 0L)));
        when(poolApi.estimateUserCostUsd(anyLong(), anyLong(), anyLong())).thenReturn(new BigDecimal("0.01"));
        when(quotaApi.precheck(anyLong(), any())).thenReturn(new UserQuotaCheckResult(true, BigDecimal.ONE, null, false));

        // SYSTEM_ONE picks jevModel even though chatModel has higher priority
        RoutedSelection s1 = router.selectCandidate(1L, 1L, "mixed", "k", 50L, 50L, Set.of(), false, ClientProtocol.SYSTEM_ONE);
        assertEquals(11L, s1.model().id());

        // CHAT picks chatModel
        RoutedSelection chat = router.selectCandidate(1L, 1L, "mixed", "k", 50L, 50L, Set.of(), false, ClientProtocol.CHAT);
        assertEquals(10L, chat.model().id());

        // Explicit CHAT model called with SYSTEM_ONE returns 400 400007
        BizException ex = assertThrows(BizException.class, () ->
                router.selectCandidate(1L, 1L, "sup_oa/mixed", "k", 50L, 50L, Set.of(), false, ClientProtocol.SYSTEM_ONE));
        assertEquals(400, ex.getHttpStatus());
        assertEquals(GatewayErrorCodes.CLIENT_PROTOCOL_UNSUPPORTED, ex.getCode());
    }

    @Test
    void validatorAndProtocolExtHandleSystemOneContract() throws Exception {
        SystemOneRequestValidator validator = new SystemOneRequestValidator();
        assertThrows(BizException.class, () -> validator.validate(
                mapper.readTree("{\"model\":\"jev\",\"stream\":true,\"state\":\"s\",\"questions\":{\"q\":{\"type\":\"noul\"}}}")));
        assertThrows(BizException.class, () -> validator.validate(
                mapper.readTree("{\"model\":\"jev\",\"state\":\"s\",\"questions\":{}}")));
        validator.validate(mapper.readTree("{\"model\":\"jev\",\"state\":{\"msg\":\"hi\"},\"questions\":{\"q\":{\"type\":\"noul\"}}}"));

        SystemOneProtocolExt ext = new SystemOneProtocolExt(mapper);
        ProviderRecord prov = new ProviderRecord(2L, "sup_jev", "Jev", BillingMode.PAY_AS_YOU_GO,
                AuthType.API_KEY, UpstreamProtocol.SYSTEM_ONE, "https://api.typesafe.ai", true,
                BigDecimal.ONE, "sup_jev", null, BigDecimal.ZERO, 0L, false, "active");
        HttpRequest req = ext.buildHttpRequest(new UpstreamInvokeContext(
                "r1", "a1", prov, "jev-latest", null, ClientProtocol.SYSTEM_ONE,
                mapper.readTree("{\"model\":\"gw-jev\",\"state\":\"charged twice\",\"questions\":{\"billing\":{\"type\":\"noul\"}}}"),
                false, "u1:s1", Duration.ofSeconds(10)
        )).build();
        assertEquals("https://api.typesafe.ai/v1/systemone", req.uri().toString());

        UpstreamParseState state = new UpstreamParseState("a1", 0L);
        List<SupplierResponse> events = ext.parseFullBody("""
                {"model":"jev-latest","answers":{"billing":{"type":"noul","noul":0.98}},"usage":{"input_tokens":120,"output_tokens":12}}
                """, state);
        assertInstanceOf(SupplierResponse.FirstValidOutput.class, events.get(0));
        SupplierResponse.StructuredResult sr = assertInstanceOf(SupplierResponse.StructuredResult.class, events.get(1));
        assertEquals(0.98, sr.payload().path("answers").path("billing").path("noul").asDouble());
        SupplierResponse.Usage u = assertInstanceOf(SupplierResponse.Usage.class, events.get(2));
        assertEquals(120L, u.inputTokens());
        assertEquals(12L, u.outputTokens());
    }

    @Test
    void systemOneSessionReturnsStructuredJsonDirectlyWithoutChatWrapping() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(2);
        ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1);
        try {
            SettingsApi settingsApi = mock(SettingsApi.class);
            when(settingsApi.current()).thenReturn(new GatewaySettingsSnapshot(
                    new BigDecimal("500"), "", "", 600L, 60L, 100L, 600L, 10L,
                    3, 300L, 60L, 3, 30L, Map.of(), "fp", 1L
            ));
            SupplierPoolApi poolApi = mock(SupplierPoolApi.class);
            UserQuotaApi quotaApi = mock(UserQuotaApi.class);
            SupplierInvocationApi invApi = mock(SupplierInvocationApi.class);
            InferenceFinalizationService finSvc = mock(InferenceFinalizationService.class);

            when(poolApi.estimateUserCostUsd(anyLong(), anyLong(), anyLong())).thenReturn(new BigDecimal("0.01"));
            when(quotaApi.reserve(anyLong(), anyString(), any())).thenReturn(
                    new UserQuotaReserveResult(true, "ures_j", BigDecimal.ONE, null, LocalDateTime.now(), false));
            when(poolApi.acquireResource(anyLong(), anyString(), anyString(), anyLong(), anyLong())).thenReturn(
                    new AcquiredResourceHandle(true, null, "sres_j", 2L, "sup_jev", BillingMode.PAY_AS_YOU_GO,
                            11L, "jev", 201L, "acc_jev", "jev", "sup_jev", true, BigDecimal.ONE, BigDecimal.ONE));

            JsonNode structured = mapper.readTree("{\"model\":\"jev-latest\",\"answers\":{\"billing\":{\"type\":\"noul\",\"noul\":0.97}}}");
            AtomicInteger calls = new AtomicInteger(0);
            when(invApi.invoke(any(SupplierRequest.class), any())).thenAnswer(inv -> {
                calls.incrementAndGet();
                SupplierRequest req = inv.getArgument(0);
                assertEquals(ClientProtocol.SYSTEM_ONE, req.requestProtocol());
                Consumer<SupplierResponse> sink = inv.getArgument(1);
                CompletableFuture<Terminal> done = new CompletableFuture<>();
                executor.execute(() -> {
                    Usage u = new Usage(req.attemptId(), 40L, 0L, 8L, 0L, true);
                    Terminal t = new Terminal(req.attemptId(), TerminalStatus.COMPLETED, u, true, true,
                            ErrorCategory.NONE, ImpactScope.REQUEST, null, 200, "stop", null);
                    sink.accept(new SupplierResponse.FirstValidOutput(req.attemptId()));
                    sink.accept(new SupplierResponse.StructuredResult(req.attemptId(), structured));
                    sink.accept(u);
                    sink.accept(t);
                    done.complete(t);
                });
                return new SupplierInvocation() {
                    @Override public void cancel() {}
                    @Override public CompletableFuture<Terminal> done() { return done; }
                };
            });

            SupplierModelView jevModel = new SupplierModelView(11L, "sup_jev/jev", "jev", 2L, "sup_jev", "Jev",
                    BillingMode.PAY_AS_YOU_GO, AuthType.API_KEY, UpstreamProtocol.SYSTEM_ONE, "jev-latest", true, 100,
                    10L, 600L, 100_000L, 512L, 60L, 5L, 30L, BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE, "active");
            GroupModelPolicyView gm = new GroupModelPolicyView(2L, 1L, "g", "g", 11L, "jev",
                    new BigDecimal("100"), 5L, 60L, 10L, 60L, 100_000L);
            UpstreamAccountCandidate acc = new UpstreamAccountCandidate(201L, "acc_jev", "jev", 2L, "sup_jev",
                    BillingMode.PAY_AS_YOU_GO, AuthType.API_KEY, UpstreamProtocol.SYSTEM_ONE, "sup_jev",
                    100, 100, null, AccountHealthStatus.AVAILABLE, 0L);

            PendingRequestRegistry registry = new PendingRequestRegistry();
            RoutedSelection sel = new RoutedSelection(InferenceRouter.SCOPE_AUTO, jevModel, gm, acc, 40L, 10L, 50L);
            PendingRequest pr = new PendingRequest("req-j1", "q_1_11_1",
                    new LeaseHandle("req-j1", 1L, 1L, 11L, 50L, 0L), sel,
                    System.currentTimeMillis(), System.currentTimeMillis() + 60_000L, LocalState.RUNNING);
            registry.register(pr);

            DeferredResult<ResponseEntity<Object>> deferred = new DeferredResult<>(5_000L);
            ShoebillProperties props = TestFixtures.defaultProperties();
            ChatStreamSession session = new ChatStreamSession(
                    "req-j1", new AuthenticatedPrincipal(1L, "k", "sb", "active", 1L, "u1", "alice", "active"),
                    "jev", "k", null, mapper.readTree("{\"model\":\"jev\",\"state\":\"x\",\"questions\":{\"billing\":{\"type\":\"noul\"}}}"),
                    "{}", false, false, 0L, "none", pr,
                    mock(RateLimiterFacade.class), registry, poolApi, invApi, quotaApi,
                    mock(InferenceRouter.class), new InferenceAffinityStore(settingsApi), finSvc,
                    new TokenEstimator(props), settingsApi, mock(ShoebillReporter.class), props, mapper,
                    executor, executor, scheduler, null, deferred, ClientProtocol.SYSTEM_ONE
            );
            pr.attachSession(session);
            session.startInitialAttempt();

            long end = System.currentTimeMillis() + 5_000L;
            while (deferred.getResult() == null && System.currentTimeMillis() < end) {
                Thread.sleep(20L);
            }
            assertNotNull(deferred.getResult());
            @SuppressWarnings("unchecked")
            ResponseEntity<Object> entity = (ResponseEntity<Object>) deferred.getResult();
            JsonNode out = (JsonNode) entity.getBody();
            assertNotNull(out);
            assertTrue(out.has("answers"));
            assertTrue(!out.has("choices"));
            assertEquals(1, calls.get());
            verify(finSvc, times(1)).finalizeAndPublish(any());
        } finally {
            executor.shutdownNow();
            scheduler.shutdownNow();
        }
    }
}
