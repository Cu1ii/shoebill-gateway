package com.shoebill.gateway.web;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.TestFixtures;
import com.shoebill.gateway.auth.AdminTokenInterceptor;
import com.shoebill.gateway.config.GatewayErrorCodes;
import com.shoebill.gateway.config.ShoebillProperties;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import com.shoebill.gateway.proxy.ChatAdmissionService;
import com.shoebill.gateway.proxy.ChatController;
import com.shoebill.gateway.proxy.ChatRequestValidator;
import com.shoebill.gateway.proxy.PendingRequestRegistry;
import com.shoebill.gateway.proxy.TokenEstimator;
import com.shoebill.gateway.proxy.UpstreamRequestFactory;
import com.shoebill.gateway.quota.QuotaSyncProducer;
import com.shoebill.gateway.records.UsageRecordWriter;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.ratelimiter.ServiceQpsGuard;
import com.shoebill.reporter.ReporterModuleFactory;
import com.shoebill.reporter.ShoebillReporter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.client.RedisTimeoutException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * L1 tests for Core Chain L1 (ServiceQpsFilter, ChatController prechecks, /v1/models),
 * L6 (GlobalExceptionAdvice Fail-Closed 503 contract), and L7 (AdminTokenInterceptor).
 */
class WebSecurityAndFilterChainTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private SimpleMeterRegistry meterRegistry;
    private ShoebillReporter reporter;
    private UsageRecordWriter usageRecordWriter;
    private ConfigSnapshotStore snapshotStore;
    private RateLimiterFacade rateLimiterFacade;
    private java.util.concurrent.ExecutorService executor;
    private java.util.concurrent.ScheduledExecutorService scheduler;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        reporter = ReporterModuleFactory.create(meterRegistry, "gw-test-1");
        usageRecordWriter = mock(UsageRecordWriter.class);
        snapshotStore = mock(ConfigSnapshotStore.class);
        rateLimiterFacade = mock(RateLimiterFacade.class);
        executor = Executors.newFixedThreadPool(2);
        scheduler = Executors.newScheduledThreadPool(1);

        GatewayConfigSnapshot snap = TestFixtures.snapshotWithUpstream(
                "http://127.0.0.1:19999/v1", true, 30L, 10L, 60L, List.of("up-key-1")
        );
        when(snapshotStore.get()).thenReturn(snap);
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        scheduler.shutdownNow();
    }

    private ChatController buildChatController() {
        ShoebillProperties props = TestFixtures.defaultProperties();
        ChatAdmissionService admissionService = new ChatAdmissionService(
                snapshotStore,
                rateLimiterFacade,
                new TokenEstimator(props),
                new PendingRequestRegistry(),
                new UpstreamRequestFactory(objectMapper),
                HttpClient.newHttpClient(),
                executor,
                executor,
                executor,
                executor,
                scheduler,
                mock(QuotaSyncProducer.class),
                usageRecordWriter,
                reporter,
                props,
                objectMapper
        );
        return new ChatController(admissionService, new ChatRequestValidator());
    }

    @Test
    void serviceQpsFilterRejectsExcessV1TrafficWith200001AndSkipsAdminPaths() throws Exception {
        ServiceQpsGuard guard = new ServiceQpsGuard(BigDecimal.ONE);
        ServiceQpsFilter filter = new ServiceQpsFilter(guard, reporter, objectMapper);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(buildChatController(), new DummyAdminController())
                .addFilters(filter)
                .setControllerAdvice(new GlobalExceptionAdvice())
                .build();

        // First call consumes the single initial token; immediate burst must trigger 429 / 200001
        int rejected = 0;
        for (int i = 0; i < 6; i++) {
            MvcResult res = mvc.perform(get("/v1/models")
                            .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY))
                    .andReturn();
            if (res.getResponse().getStatus() == 429) {
                rejected++;
                String body = res.getResponse().getContentAsString();
                assertTrue(body.contains("\"code\":\"200001\""), "Expected 200001: " + body);
                assertTrue(!body.contains("\"type\""), "Must not contain type field: " + body);
            }
        }
        assertTrue(rejected >= 4, "Expected burst requests to be rejected by ServiceQpsFilter, got " + rejected);

        double metricCount = meterRegistry.get("shoebill.service.qps.rejected")
                .tag("instance", "gw-test-1")
                .counter()
                .count();
        assertEquals(rejected, (int) metricCount);

        // Non-/v1/ paths must never be blocked by ServiceQpsFilter
        mvc.perform(get("/admin/api/ping"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
    }

    @Test
    void chatPrechecksEnforceAuthModelAndGroupAuthorizationAndWriteExcludedRecords() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(buildChatController())
                .setControllerAdvice(new GlobalExceptionAdvice())
                .build();

        String validBody = """
                {"model":"gpt-4.1","messages":[{"role":"user","content":"hi"}],"reasoning_effort":"medium"}
                """;

        // 1. Missing Authorization -> 401 / 100001 + WWW-Authenticate: Bearer
        mvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_API_KEY))
                .andExpect(content().string(not(containsString("\"type\""))));

        // 2. Disabled user's key -> 401 / 100001
        mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.DISABLED_USER_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_API_KEY));

        // 3. Disabled or non-existent model -> 404 / 100003
        mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"disabled-model","messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.MODEL_NOT_FOUND));

        // 4. Unmounted model for user's group -> 403 / 100004
        mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"model":"group-b-only-model","messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.MODEL_FORBIDDEN));

        // 5. Malformed request body -> 400 / 100006
        mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_REQUEST));

        // 6. GET /v1/models returns only active + group-authorized models
        mvc.perform(get("/v1/models")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.object").value("list"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value("gpt-4.1"))
                .andExpect(jsonPath("$.data[0].owned_by").value("mock-provider"));

        // Verify 4 excluded reject rows were enqueued with zero cost
        ArgumentCaptor<UsageRecordRow> captor = ArgumentCaptor.forClass(UsageRecordRow.class);
        org.mockito.Mockito.verify(usageRecordWriter, org.mockito.Mockito.times(4)).enqueue(captor.capture());
        List<String> reasons = new ArrayList<>();
        for (UsageRecordRow row : captor.getAllValues()) {
            assertEquals("rejected", row.getDisposition());
            assertEquals(0, row.getCostUsd().compareTo(BigDecimal.ZERO));
            reasons.add(row.getRejectReason());
        }
        assertEquals(List.of("invalid_api_key", "invalid_api_key", "model_not_found", "model_forbidden"), reasons);
    }

    @Test
    void globalExceptionAdviceEnforcesFailClosed503WithoutLeakingInternals() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new FaultyController())
                .setControllerAdvice(new GlobalExceptionAdvice())
                .build();

        for (String fault : List.of("redis", "sql", "spring-dao", "wrapped-timeout")) {
            mvc.perform(get("/admin/api/fault").param("kind", fault))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.DEPENDENCY_UNAVAILABLE))
                    .andExpect(jsonPath("$.error.message")
                            .value("Service temporarily unavailable, please try again later."))
                    .andExpect(content().string(not(containsString("Redis"))))
                    .andExpect(content().string(not(containsString("10.0.0.99"))))
                    .andExpect(content().string(not(containsString("\"type\""))));
        }

        // Unhandled non-dependency exception -> 500 / 500002
        mvc.perform(get("/admin/api/fault").param("kind", "unknown"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INTERNAL_ERROR))
                .andExpect(content().string(not(containsString("secret-boom"))));

        // Malformed query param on /admin/api/* -> 400 / 400001
        mvc.perform(get("/admin/api/bad-int").param("id", "not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.ADMIN_INVALID_PARAM));
    }

    @Test
    void adminTokenInterceptorEnforcesConfiguredTokenAndAllowsBlankMode() throws Exception {
        ShoebillProperties securedProps = TestFixtures.properties("admin-secret-999", TestFixtures.INTERNAL_TOKEN, 1L);
        MockMvc securedMvc = MockMvcBuilders.standaloneSetup(new DummyAdminController())
                .addInterceptors(new AdminTokenInterceptor(securedProps, objectMapper))
                .build();

        // Missing token -> 401 / 100002
        securedMvc.perform(get("/admin/api/ping"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.ADMIN_UNAUTHORIZED))
                .andExpect(content().string(not(containsString("\"type\""))));

        // Wrong token -> 401 / 100002
        securedMvc.perform(get("/admin/api/ping").header("X-Admin-Token", "wrong"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.ADMIN_UNAUTHORIZED));

        // Valid X-Admin-Token -> 200
        securedMvc.perform(get("/admin/api/ping").header("X-Admin-Token", "admin-secret-999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));

        // Valid Authorization: Bearer -> 200
        securedMvc.perform(get("/admin/api/ping").header("Authorization", "Bearer admin-secret-999"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));

        // Blank admin-token -> open local mode -> 200 without headers
        ShoebillProperties openProps = TestFixtures.properties("", TestFixtures.INTERNAL_TOKEN, 1L);
        MockMvc openMvc = MockMvcBuilders.standaloneSetup(new DummyAdminController())
                .addInterceptors(new AdminTokenInterceptor(openProps, objectMapper))
                .build();
        openMvc.perform(get("/admin/api/ping"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
    }

    @RestController
    static class DummyAdminController {
        @GetMapping("/admin/api/ping")
        Map<String, Object> ping() {
            return Map.of("ok", true);
        }
    }

    @RestController
    static class FaultyController {
        @GetMapping("/admin/api/fault")
        Map<String, Object> fault(@RequestParam("kind") String kind) throws Exception {
            switch (kind) {
                case "redis" -> throw new RedisTimeoutException("Redis 10.0.0.99:6379 timeout 500ms");
                case "sql" -> throw new SQLException("MySQL 10.0.0.99 connection refused");
                case "spring-dao" -> throw new QueryTimeoutException("Hikari pool exhausted");
                case "wrapped-timeout" -> throw new RuntimeException("outer", new TimeoutException("inner timeout"));
                default -> throw new IllegalStateException("secret-boom");
            }
        }

        @GetMapping("/admin/api/bad-int")
        Map<String, Object> badInt(@RequestParam("id") long id) {
            return Map.of("id", id);
        }
    }
}
