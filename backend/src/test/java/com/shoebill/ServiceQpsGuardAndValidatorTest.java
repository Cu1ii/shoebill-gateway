package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.web.ApiErrorResponse;
import com.shoebill.common.web.BizException;
import com.shoebill.consumption.api.UserQuotaAdminApi;
import com.shoebill.consumption.internal.mapper.UserQuotaMapper;
import com.shoebill.consumption.internal.service.UserBudgetService;
import com.shoebill.inference.internal.service.ChatRequestValidator;
import com.shoebill.ratelimiter.api.ServiceQpsGuard;
import com.shoebill.resourcegroup.internal.admin.ResourceGroupDtos.UpsertGroupModelItemReq;
import com.shoebill.resourcegroup.internal.mapper.GroupModelMapper;
import com.shoebill.resourcegroup.internal.mapper.UserGroupMapper;
import com.shoebill.resourcegroup.internal.mapper.UserGroupMembershipMapper;
import com.shoebill.resourcegroup.internal.service.ResourceGroupService;
import com.shoebill.resourcegroup.internal.service.ResourceGroupSnapshotStore;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.internal.admin.SupplierAdminService;
import com.shoebill.supplier.internal.admin.SupplierDtos.ModelUpsertReq;
import com.shoebill.supplier.internal.crypto.CredentialCipher;
import com.shoebill.supplier.internal.mapper.ModelMapper;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.ProviderMapper;
import com.shoebill.supplier.internal.mapper.SupplierBalanceLedgerMapper;
import com.shoebill.supplier.internal.mapper.UpstreamCredentialMapper;
import com.shoebill.supplier.internal.mapper.UpstreamEntitlementWindowMapper;
import com.shoebill.supplier.internal.service.SupplierBalanceService;
import com.shoebill.supplier.internal.service.SupplierHealthStore;
import com.shoebill.supplier.internal.service.SupplierReadRepository;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.transaction.support.TransactionTemplate;

class ServiceQpsGuardAndValidatorTest {

    private final ChatRequestValidator chatValidator = new ChatRequestValidator();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void serviceQpsGuardConstructUpdateAndGetQps() {
        ServiceQpsGuard guard = new ServiceQpsGuard(new BigDecimal("500"));
        assertEquals(new BigDecimal("500"), guard.getCurrentQps());

        guard.updateQps(new BigDecimal("250"));
        assertEquals(new BigDecimal("250"), guard.getCurrentQps());
        assertTrue(guard.tryAcquire());

        assertThrows(IllegalArgumentException.class, () -> new ServiceQpsGuard(new BigDecimal("0.5")));
        assertThrows(IllegalArgumentException.class, () -> guard.updateQps(new BigDecimal("0.99")));
    }

    @Test
    void chatRequestValidatorRejectsInvalidRequestsWith100006() throws Exception {
        assertDoesNotThrow(() -> chatValidator.validate(objectMapper.readTree(
                "{ \"model\": \"gpt-4.1\", \"messages\": [{\"role\":\"user\",\"content\":\"hi\"}], \"stream\": true }"
        )));
        assertEquals("100006", assertThrows(BizException.class, () -> chatValidator.validate(
                objectMapper.readTree("{ \"messages\": [{\"role\":\"user\",\"content\":\"hi\"}] }"))).getCode());
        assertEquals("100006", assertThrows(BizException.class, () -> chatValidator.validate(
                objectMapper.readTree("{ \"model\": \"gpt-4.1\", \"messages\": [] }"))).getCode());
        assertEquals("100006", assertThrows(BizException.class, () -> chatValidator.validate(
                objectMapper.readTree("{ \"model\": \"gpt-4.1\", \"messages\": [{\"role\":\"user\",\"content\":\"hi\"}], \"max_tokens\": 0 }"))).getCode());
    }

    @Test
    void resourceGroupAndSupplierValidationEnforcesPercentAndPricingRules() {
        ResourceGroupService rgService = new ResourceGroupService(
                mock(UserGroupMapper.class),
                mock(UserGroupMembershipMapper.class),
                mock(GroupModelMapper.class),
                mock(SupplierCatalogApi.class),
                mock(ResourceGroupSnapshotStore.class),
                mock(RedissonClient.class),
                mock(TransactionTemplate.class)
        );
        BizException exceededEx = assertThrows(BizException.class,
                () -> rgService.replaceGroupModels(100L, List.of(
                        new UpsertGroupModelItemReq(1L, 60, 10L, 100L),
                        new UpsertGroupModelItemReq(2L, 50, 10L, 100L))));
        assertEquals("400002", exceededEx.getCode());

        assertEquals("400001", assertThrows(BizException.class,
                () -> rgService.replaceGroupModels(100L, List.of(
                        new UpsertGroupModelItemReq(1L, 0, 10L, 100L)))).getCode());

        SupplierAdminService supplierAdmin = new SupplierAdminService(
                mock(ProviderMapper.class),
                mock(ProviderKeyMapper.class),
                mock(UpstreamCredentialMapper.class),
                mock(CredentialCipher.class),
                mock(ModelMapper.class),
                mock(SupplierBalanceLedgerMapper.class),
                mock(UpstreamEntitlementWindowMapper.class),
                mock(SupplierReadRepository.class),
                mock(SupplierHealthStore.class),
                mock(SupplierBalanceService.class)
        );
        assertEquals("400001", assertThrows(BizException.class, () -> supplierAdmin.createModel(
                new ModelUpsertReq("gpt-4.1", "gpt-4.1", 1L, 10L, null, null, 5L, 4096L, 600L, 60L,
                        new BigDecimal("-0.1"), BigDecimal.ZERO, BigDecimal.ONE, "active"))).getCode());

        UserBudgetService budgetService = new UserBudgetService(
                mock(RedissonClient.class),
                mock(UserQuotaMapper.class),
                TestFixtures.defaultProperties(),
                objectMapper
        );
        assertEquals("400001", assertThrows(BizException.class,
                () -> budgetService.upsertUserQuota(1L, "usr_1", "5h", BigDecimal.ZERO, true)).getCode());
    }

    @Test
    void apiErrorResponseSerializationHasNoTypeField() throws Exception {
        ApiErrorResponse normal = ApiErrorResponse.of("500001", "dependency unavailable");
        String normalJson = objectMapper.writeValueAsString(normal);
        assertFalse(normalJson.contains("\"type\""), "normal response must not contain type field: " + normalJson);
        JsonNode normalNode = objectMapper.readTree(normalJson);
        assertNotNull(normalNode.get("error"));
        assertEquals("500001", normalNode.get("error").get("code").asText());
        assertNull(normalNode.get("type"));

        ApiErrorResponse quota = ApiErrorResponse.insufficientQuota(
                "100005", "insufficient quota", new BigDecimal("0.000000"), "2026-12-29 06:00:00");
        String quotaJson = objectMapper.writeValueAsString(quota);
        assertFalse(quotaJson.contains("\"type\""), "quota response must not contain type field: " + quotaJson);
        JsonNode errorNode = objectMapper.readTree(quotaJson).get("error");
        assertEquals("100005", errorNode.get("code").asText());
        assertTrue(errorNode.has("remaining_quota_usd"));
        assertTrue(errorNode.has("reset_time"));
    }
}
