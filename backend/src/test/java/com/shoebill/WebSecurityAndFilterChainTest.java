package com.shoebill;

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
import com.shoebill.common.auth.AdminTokenInterceptor;
import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.config.ShoebillProperties;
import com.shoebill.common.web.GlobalExceptionAdvice;
import com.shoebill.consumption.api.UserQuotaApi;
import com.shoebill.identity.dto.AuthenticatedPrincipal;
import com.shoebill.identity.api.IdentityApi;
import com.shoebill.inference.internal.service.ChatAdmissionService;
import com.shoebill.inference.internal.service.ChatRequestValidator;
import com.shoebill.inference.internal.service.InferenceAffinityStore;
import com.shoebill.inference.internal.service.InferenceFinalizationService;
import com.shoebill.inference.internal.service.InferenceRouter;
import com.shoebill.inference.internal.service.PendingRequestRegistry;
import com.shoebill.inference.internal.service.TokenEstimator;
import com.shoebill.inference.internal.web.ChatController;
import com.shoebill.inference.internal.web.ServiceQpsFilter;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import com.shoebill.ratelimiter.api.ServiceQpsGuard;
import com.shoebill.reporter.api.ReporterModuleFactory;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.resourcegroup.dto.UserGroupView;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.api.SupplierInvocationApi;
import com.shoebill.supplier.api.SupplierPoolApi;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.client.RedisTimeoutException;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

class WebSecurityAndFilterChainTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private SimpleMeterRegistry meterRegistry;
    private ShoebillReporter reporter;
    private IdentityApi identityApi;
    private ResourceGroupApi resourceGroupApi;
    private SupplierCatalogApi supplierCatalogApi;
    private SupplierPoolApi supplierPoolApi;
    private UserQuotaApi userQuotaApi;
    private InferenceFinalizationService finalizationService;
    private RateLimiterFacade rateLimiterFacade;
    private SettingsApi settingsApi;
    private java.util.concurrent.ExecutorService executor;
    private ScheduledExecutorService scheduler;

    @BeforeEach
    void setUp() {
        meterRegistry = new SimpleMeterRegistry();
        reporter = ReporterModuleFactory.create(meterRegistry, "gw-test-1");
        identityApi = mock(IdentityApi.class);
        resourceGroupApi = mock(ResourceGroupApi.class);
        supplierCatalogApi = mock(SupplierCatalogApi.class);
        supplierPoolApi = mock(SupplierPoolApi.class);
        userQuotaApi = mock(UserQuotaApi.class);
        finalizationService = mock(InferenceFinalizationService.class);
        rateLimiterFacade = mock(RateLimiterFacade.class);
        settingsApi = mock(SettingsApi.class);
        executor = Executors.newFixedThreadPool(2);
        scheduler = Executors.newScheduledThreadPool(1);

        when(identityApi.authenticateGatewayKey(TestFixtures.ACTIVE_API_KEY)).thenReturn(Optional.of(
                new AuthenticatedPrincipal(201L, "key_201", "sb-sk-test...0001", "active",
                        101L, "usr_101", "alice", "active")
        ));
        when(resourceGroupApi.getUserGroup(101L)).thenReturn(
                new UserGroupView(1L, "default", "默认组", true, 100L)
        );
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        scheduler.shutdownNow();
    }

    private ChatController buildChatController() {
        ShoebillProperties props = TestFixtures.defaultProperties();
        InferenceAffinityStore affinityStore = new InferenceAffinityStore(settingsApi);
        InferenceRouter router = new InferenceRouter(
                supplierCatalogApi, supplierPoolApi, resourceGroupApi, userQuotaApi, affinityStore);
        ChatAdmissionService admissionService = new ChatAdmissionService(
                identityApi, resourceGroupApi, supplierCatalogApi, supplierPoolApi,
                mock(SupplierInvocationApi.class), userQuotaApi, router, affinityStore, finalizationService,
                rateLimiterFacade, new TokenEstimator(props), new PendingRequestRegistry(),
                settingsApi, reporter, props, objectMapper, executor, executor, scheduler
        );
        return new ChatController(admissionService, new ChatRequestValidator());
    }

    @Test
    void serviceQpsFilterRejectsExcessV1TrafficWith200001AndSkipsAdminPaths() throws Exception {
        ServiceQpsGuard guard = new ServiceQpsGuard(BigDecimal.ONE);
        ServiceQpsFilter filter = new ServiceQpsFilter(guard, reporter, objectMapper);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(buildChatController(), new DummyProbeController())
                .addFilters(filter)
                .setControllerAdvice(new GlobalExceptionAdvice())
                .build();

        int rejected = 0;
        for (int i = 0; i < 6; i++) {
            MvcResult res = mvc.perform(get("/v1/models")
                            .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY))
                    .andReturn();
            if (res.getResponse().getStatus() == 429) {
                rejected++;
                String body = res.getResponse().getContentAsString();
                assertTrue(body.contains("\"code\":\"200001\""));
                assertTrue(!body.contains("\"type\""));
            }
        }
        assertTrue(rejected >= 4);
        assertEquals(rejected, (int) meterRegistry.get("shoebill.service.qps.rejected")
                .tag("instance", "gw-test-1").counter().count());

        mvc.perform(get("/admin/api/ping"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ok").value(true));
    }

    @Test
    void globalExceptionAdviceReturnsFailClosed503AndAdminTokenInterceptorProtectsAdminApi() throws Exception {
        ShoebillProperties props = TestFixtures.properties("secret-admin-tok", TestFixtures.INTERNAL_TOKEN, 1L);
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DummyProbeController())
                .addInterceptors(new AdminTokenInterceptor(props, objectMapper))
                .setControllerAdvice(new GlobalExceptionAdvice())
                .build();

        mvc.perform(get("/admin/api/ping"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.ADMIN_UNAUTHORIZED))
                .andExpect(content().string(not(containsString("\"type\""))));

        mvc.perform(get("/admin/api/ping")
                        .header("X-Admin-Token", "secret-admin-tok"))
                .andExpect(status().isOk());

        mvc.perform(get("/admin/api/boom-redis")
                        .header("X-Admin-Token", "secret-admin-tok"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.DEPENDENCY_UNAVAILABLE))
                .andExpect(content().string(not(containsString("Redis"))));

        mvc.perform(get("/admin/api/boom-sql")
                        .header("X-Admin-Token", "secret-admin-tok"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.DEPENDENCY_UNAVAILABLE))
                .andExpect(content().string(not(containsString("MySQL"))));
    }

    @Test
    void chatPrechecksEnforceAuthAndModelNotFoundWithoutTypeField() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(buildChatController())
                .setControllerAdvice(new GlobalExceptionAdvice())
                .build();
        String validBody = """
                {"model":"gpt-4.1","messages":[{"role":"user","content":"hi"}]}
                """;
        mvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_API_KEY))
                .andExpect(content().string(not(containsString("\"type\""))));

        mvc.perform(post("/v1/chat/completions")
                        .header("Authorization", "Bearer " + TestFixtures.ACTIVE_API_KEY)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validBody))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.MODEL_NOT_FOUND))
                .andExpect(content().string(not(containsString("\"type\""))));
    }

    @RestController
    static class DummyProbeController {
        @GetMapping("/admin/api/ping")
        public Map<String, Object> ping() {
            return Map.of("ok", true);
        }

        @GetMapping("/admin/api/boom-redis")
        public Map<String, Object> boomRedis() {
            throw new RedisTimeoutException("Redis command timeout after 500ms");
        }

        @GetMapping("/admin/api/boom-sql")
        public Map<String, Object> boomSql() throws SQLException {
            throw new SQLException("MySQL communications link failure");
        }
    }
}
