package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.common.pubsub.ConfigReloadBroadcaster;
import com.shoebill.common.web.BizException;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.AccountQuotaDashboardResponse;
import com.shoebill.consumption.internal.mapper.ConsumptionSettlementMapper;
import com.shoebill.consumption.internal.mapper.UsageRecordMapper;
import com.shoebill.consumption.internal.mapper.entity.AccountQuotaTrendAggRow;
import com.shoebill.consumption.internal.mapper.entity.ProviderModelWindowAggRow;
import com.shoebill.consumption.internal.service.ConsumptionAnalyticsService;
import com.shoebill.consumption.internal.service.UserBudgetService;
import com.shoebill.reporter.api.ReporterModuleFactory;
import com.shoebill.reporter.dto.RequestMetricEvent;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.settings.dto.GatewaySettingsSnapshot;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.settings.internal.mapper.GatewaySettingMapper;
import com.shoebill.settings.internal.service.SettingsService;
import com.shoebill.supplier.dto.AuthType;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.dto.UpstreamProtocol;
import com.shoebill.supplier.dto.AccountHealthStatus;
import com.shoebill.supplier.dto.ProviderAccountSummary;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.api.SupplierSettlementApi;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

class AccountQuotaMetricsAndDashboardTest {

    @Test
    void reporterRecordsAccountCostTokensAndRequestsWithKeyDimensions() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ShoebillReporter reporter = ReporterModuleFactory.create(registry, "gw-test-1");

        reporter.recordRequest(new RequestMetricEvent(
                "gpt-5", "default-group", "OpenAI", "openai-acct-1",
                "direct_allow", "none", "none", "upstream_ok",
                0L, 250L, true, new BigDecimal("0.012500"), 1000L, 400L, 200L
        ));
        reporter.recordRequest(new RequestMetricEvent(
                "gpt-5", "default-group", "OpenAI", "none",
                "rejected", "model_forbidden", "none", "excluded",
                0L, 0L, false, BigDecimal.ZERO, 100L, 500L, 0L
        ));

        Counter acctCost = registry.find("shoebill.account.cost.usd")
                .tag("provider", "OpenAI").tag("provider_key", "openai-acct-1").tag("model", "gpt-5").counter();
        assertNotNull(acctCost);
        assertEquals(0.0125d, acctCost.count(), 1e-9);

        Counter cachedIn = registry.find("shoebill.tokens")
                .tag("provider", "OpenAI").tag("provider_key", "openai-acct-1")
                .tag("model", "gpt-5").tag("token_type", "cached_input").counter();
        assertNotNull(cachedIn);
        assertEquals(400.0d, cachedIn.count(), 1e-6);

        assertNull(registry.find("shoebill.account.requests").tag("provider_key", "none").counter());
    }

    @Test
    void consumptionAnalyticsAggregatesAccountQuotaWindowsAndTrend() {
        UsageRecordMapper usageRecordMapper = mock(UsageRecordMapper.class);
        SupplierCatalogApi catalogApi = mock(SupplierCatalogApi.class);
        SettingsApi settingsApi = mock(SettingsApi.class);

        when(settingsApi.current()).thenReturn(new GatewaySettingsSnapshot(
                new BigDecimal("500"), "", "http://grafana.local/d/shoebill-account-quota?kiosk",
                600L, 60L, 100L, 600L, 10L, 3, 300L, 60L, 3, 30L, Map.of(), "fp", 1L
        ));
        when(catalogApi.listAllModels()).thenReturn(List.of(
                new SupplierModelView(10L, "sup_1/gpt-5", "gpt-5", 1L, "sup_1", "OpenAI",
                        BillingMode.PAY_AS_YOU_GO, AuthType.API_KEY, UpstreamProtocol.OPENAI_CHAT, "gpt-5", true, 100,
                        10L, null, null, 4096L, 60L, 5L, 30L,
                        new BigDecimal("1.250000"), new BigDecimal("0.125000"), new BigDecimal("10.000000"),
                        BigDecimal.ONE, "active")
        ));
        when(catalogApi.listAccountSummaries()).thenReturn(List.of(
                new ProviderAccountSummary(101L, "acc_101", "acct-alpha", 1L, "sup_1", "OpenAI",
                        BillingMode.PAY_AS_YOU_GO, AuthType.API_KEY, "****aaaa", "sup_1",
                        AccountHealthStatus.AVAILABLE, "active", BigDecimal.ZERO)
        ));

        ProviderModelWindowAggRow row = new ProviderModelWindowAggRow();
        row.setProviderId(1L);
        row.setProviderKeyId(101L);
        row.setProviderKeyName("acct-alpha");
        row.setModelId(10L);
        row.setModelCode("gpt-5");
        row.setRequests5h(3L);
        row.setInputTokens5h(1000L);
        row.setCachedInputTokens5h(400L);
        row.setOutputTokens5h(200L);
        row.setCostUsd5h(new BigDecimal("0.050000"));
        row.setRequests1w(10L);
        row.setInputTokens1w(5000L);
        row.setCachedInputTokens1w(2500L);
        row.setOutputTokens1w(1000L);
        row.setCostUsd1w(new BigDecimal("0.250000"));
        row.setRequests1m(25L);
        row.setInputTokens1m(12000L);
        row.setCachedInputTokens1m(5000L);
        row.setOutputTokens1m(2500L);
        row.setCostUsd1m(new BigDecimal("0.600000"));

        when(usageRecordMapper.aggregateProviderModelsWindow(any(), any(), any(), any(), any()))
                .thenReturn(List.of(row));
        when(usageRecordMapper.aggregateProviderKeyModelsWindow(any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of(row));

        AccountQuotaTrendAggRow tRow = new AccountQuotaTrendAggRow();
        tRow.setBucketIndex(2L);
        tRow.setRequestCount(3L);
        tRow.setInputTokens(1000L);
        tRow.setCachedInputTokens(400L);
        tRow.setOutputTokens(200L);
        tRow.setCostUsd(new BigDecimal("0.050000"));
        when(usageRecordMapper.aggregateAccountQuotaTrend(any(), anyLong(), any(), any(), any()))
                .thenReturn(List.of(tRow));

        ConsumptionAnalyticsService svc = new ConsumptionAnalyticsService(
                usageRecordMapper,
                mock(ConsumptionSettlementMapper.class),
                catalogApi,
                mock(SupplierSettlementApi.class),
                mock(UserBudgetService.class),
                settingsApi
        );
        AccountQuotaDashboardResponse resp = svc.getAccountQuotaDashboard(null, null, null, "5h");
        assertEquals("http://grafana.local/d/shoebill-account-quota?kiosk", resp.grafanaQuotaEmbedUrl());
        assertEquals("5h", resp.activeWindow());
        assertEquals(0, new BigDecimal("0.050000").compareTo(resp.summary5h().costUsd()));
        assertEquals(0, new BigDecimal("0.600000").compareTo(resp.summary1m().costUsd()));
        assertEquals(14500L, resp.summary1m().totalTokens());
        assertEquals(1, resp.providerModels().size());
        assertEquals("acct-alpha", resp.providerKeyModels().get(0).providerKeyName());
        assertEquals("****aaaa", resp.providerKeyModels().get(0).providerKeyMask());
        assertEquals(24, resp.trend().size());
        assertEquals(400L, resp.trend().get(2).cachedInputTokens());
        assertEquals(600L, resp.trend().get(2).uncachedInputTokens());
        assertEquals("现在", resp.trend().get(23).label());
    }

    @Test
    void settingsServiceValidatesQuotaEmbedUrl() {
        SettingsService svc = new SettingsService(
                mock(GatewaySettingMapper.class),
                TestFixtures.defaultProperties(),
                mock(ConfigReloadBroadcaster.class),
                mock(ApplicationEventPublisher.class)
        );
        svc.validatePatch(Map.of("grafana_quota_embed_url", "http://grafana.internal:3000/d/quota"));
        svc.validatePatch(Map.of("grafana_quota_embed_url", ""));
        assertThrows(BizException.class,
                () -> svc.validatePatch(Map.of("grafana_quota_embed_url", "ftp://bad.url")));
    }
}
