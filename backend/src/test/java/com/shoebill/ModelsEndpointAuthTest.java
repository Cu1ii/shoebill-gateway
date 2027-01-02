package com.shoebill;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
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
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.resourcegroup.dto.UserGroupView;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.api.SupplierInvocationApi;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.api.SupplierPoolApi;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.dto.UpstreamProtocol;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class ModelsEndpointAuthTest {

    private static final String ACTIVE_USER_KEY = "sb-sk-active-user-key-0001";
    private static final String DISABLED_USER_KEY = "sb-sk-disabled-user-key-0002";

    @Test
    void listModelsRejectsDisabledOrMissingUserAndAllowsActiveUser() throws Exception {
        IdentityApi identityApi = mock(IdentityApi.class);
        ResourceGroupApi resourceGroupApi = mock(ResourceGroupApi.class);
        SupplierCatalogApi supplierCatalogApi = mock(SupplierCatalogApi.class);
        SupplierPoolApi supplierPoolApi = mock(SupplierPoolApi.class);
        UserQuotaApi userQuotaApi = mock(UserQuotaApi.class);
        SettingsApi settingsApi = mock(SettingsApi.class);

        when(identityApi.authenticateGatewayKey(ACTIVE_USER_KEY)).thenReturn(Optional.of(
                new AuthenticatedPrincipal(201L, "key_201", "sb-sk-act...0001", "active",
                        101L, "usr_101", "alice", "active")
        ));
        when(identityApi.authenticateGatewayKey(DISABLED_USER_KEY)).thenReturn(Optional.empty());
        when(resourceGroupApi.getUserGroup(101L)).thenReturn(
                new UserGroupView(1L, "group-a", "group-a", true, 100L)
        );
        when(resourceGroupApi.getAuthorizedModels(1L)).thenReturn(List.of(
                new GroupModelPolicyView(1001L, 1L, "group-a", "group-a", 10L, "gpt-4.1",
                        new BigDecimal("100"), 5L, 10L, 10L, 600L, 100_000L)
        ));
        when(supplierCatalogApi.findByModelId(10L)).thenReturn(Optional.of(
                new SupplierModelView(10L, "sup_1/gpt-4.1", "gpt-4.1", 100L, "sup_1", "mock-provider",
                        BillingMode.PAY_AS_YOU_GO, AuthType.API_KEY, UpstreamProtocol.OPENAI_CHAT, "upstream-gpt-4.1", true, 100,
                        10L, 600L, 100_000L, 256L, 60L, 5L, 30L,
                        BigDecimal.ONE, BigDecimal.ZERO, BigDecimal.ONE, BigDecimal.ONE, "active")
        ));

        ShoebillProperties props = TestFixtures.defaultProperties();
        InferenceAffinityStore affinityStore = new InferenceAffinityStore(settingsApi);
        InferenceRouter router = new InferenceRouter(
                supplierCatalogApi, supplierPoolApi, resourceGroupApi, userQuotaApi, affinityStore);
        ChatAdmissionService admissionService = new ChatAdmissionService(
                identityApi, resourceGroupApi, supplierCatalogApi, supplierPoolApi,
                mock(SupplierInvocationApi.class), userQuotaApi,
                router, affinityStore, mock(InferenceFinalizationService.class),
                mock(RateLimiterFacade.class), new TokenEstimator(props), new PendingRequestRegistry(),
                settingsApi, mock(ShoebillReporter.class), props, new ObjectMapper(),
                mock(ExecutorService.class), mock(ExecutorService.class), mock(ScheduledExecutorService.class)
        );

        MockMvc mvc = MockMvcBuilders.standaloneSetup(new ChatController(admissionService, new ChatRequestValidator()))
                .setControllerAdvice(new GlobalExceptionAdvice())
                .build();

        mvc.perform(get("/v1/models")
                        .header("Authorization", "Bearer " + ACTIVE_USER_KEY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.object").value("list"))
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].id").value("gpt-4.1"))
                .andExpect(jsonPath("$.data[0].supplier_model_code").value("sup_1/gpt-4.1"));

        mvc.perform(get("/v1/models")
                        .header("Authorization", "Bearer " + DISABLED_USER_KEY))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_API_KEY))
                .andExpect(content().string(not(containsString("\"type\""))));

        mvc.perform(get("/v1/models"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.error.code").value(GatewayErrorCodes.INVALID_API_KEY));
    }
}
