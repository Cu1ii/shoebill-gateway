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
import com.shoebill.gateway.admin.AdminDtos.AccountQuotaDashboardResponse;
import com.shoebill.gateway.admin.AdminDtos.ProviderKeyCreateReq;
import com.shoebill.gateway.admin.AdminDtos.SettingsUpdateReq;
import com.shoebill.gateway.admin.AdminRequestValidator;
import com.shoebill.gateway.admin.DashboardService;
import com.shoebill.gateway.mapper.UsageRecordMapper;
import com.shoebill.gateway.mapper.entity.AccountQuotaTrendAggRow;
import com.shoebill.gateway.mapper.entity.ProviderModelWindowAggRow;
import com.shoebill.gateway.proxy.PendingRequestRegistry;
import com.shoebill.gateway.proxy.UpstreamRequestFactory;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ProviderKeyMeta;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.UpstreamKeyCredential;
import com.shoebill.gateway.web.BizException;
import com.shoebill.ratelimiter.RateLimiterFacade;
import com.shoebill.reporter.ReporterModuleFactory;
import com.shoebill.reporter.RequestMetricEvent;
import com.shoebill.reporter.ShoebillReporter;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AccountQuotaMetricsAndDashboardTest {

    @Test
    void reporterRecordsAccountCostTokensAndRequestsWithKeyDimensions() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ShoebillReporter reporter = ReporterModuleFactory.create(registry, "gw-test-1");

        reporter.recordRequest(new RequestMetricEvent(
                "gpt-5",
                "default-group",
                "OpenAI",
                "openai-acct-1",
                "direct_allow",
                "none",
                "none",
                "upstream_ok",
                0L,
                250L,
                true,
                new BigDecimal("0.012500"),
                1000L,
                400L,
                200L
        ));

        // Second call with cached > input to verify clamping and zero-cost omission
        reporter.recordRequest(new RequestMetricEvent(
                "gpt-5",
                "default-group",
                "OpenAI",
                "none",
                "rejected",
                "model_forbidden",
                "none",
                "excluded",
                0L,
                0L,
                false,
                BigDecimal.ZERO,
                100L,
                500L,
                0L
        ));

        Counter acctCost = registry.find("shoebill.account.cost.usd")
                .tag("provider", "OpenAI")
                .tag("provider_key", "openai-acct-1")
                .tag("model", "gpt-5")
                .counter();
        assertNotNull(acctCost);
        assertEquals(0.0125d, acctCost.count(), 1e-9);

        Counter uncachedIn = registry.find("shoebill.tokens")
                .tag("provider", "OpenAI")
                .tag("provider_key", "openai-acct-1")
                .tag("model", "gpt-5")
                .tag("token_type", "uncached_input")
                .counter();
        Counter cachedIn = registry.find("shoebill.tokens")
                .tag("provider", "OpenAI")
                .tag("provider_key", "openai-acct-1")
                .tag("model", "gpt-5")
                .tag("token_type", "cached_input")
                .counter();
        Counter outTok = registry.find("shoebill.tokens")
                .tag("provider", "OpenAI")
                .tag("provider_key", "openai-acct-1")
                .tag("model", "gpt-5")
                .tag("token_type", "output")
                .counter();
        assertNotNull(uncachedIn);
        assertNotNull(cachedIn);
        assertNotNull(outTok);
        assertEquals(600.0d, uncachedIn.count(), 1e-6);
        assertEquals(400.0d, cachedIn.count(), 1e-6);
        assertEquals(200.0d, outTok.count(), 1e-6);

        Counter acctReq = registry.find("shoebill.account.requests")
                .tag("provider", "OpenAI")
                .tag("provider_key", "openai-acct-1")
                .tag("model", "gpt-5")
                .counter();
        assertNotNull(acctReq);
        assertEquals(1.0d, acctReq.count(), 1e-6);

        // provider_key = "none" should NOT increment shoebill.account.requests
        assertNull(registry.find("shoebill.account.requests").tag("provider_key", "none").counter());

        // Second event had cached clamped to 100 and uncached=0, output=0 -> uncached_input/output not registered for "none"
        assertNull(registry.find("shoebill.tokens")
                .tag("provider_key", "none")
                .tag("token_type", "uncached_input")
                .counter());
        Counter clampedCached = registry.find("shoebill.tokens")
                .tag("provider_key", "none")
                .tag("token_type", "cached_input")
                .counter();
        assertNotNull(clampedCached);
        assertEquals(100.0d, clampedCached.count(), 1e-6);
    }

    @Test
    void upstreamRequestFactoryRoundRobinsCredentialsAndReturnsKeyIdentity() {
        UpstreamRequestFactory factory = new UpstreamRequestFactory(new ObjectMapper());
        ModelPolicy model = new ModelPolicy(
                10L, "gpt-5", 1L, "OpenAI", "https://api.openai.com/v1", true, "gpt-5",
                10L, null, null, 4096L, 60L, 5L, 30L,
                new BigDecimal("1.25"), new BigDecimal("0.125"), new BigDecimal("10.0"),
                "active",
                List.of("sk-1111aaaa", "sk-2222bbbb"),
                List.of(
                        new UpstreamKeyCredential(101L, "acct-alpha", "sk-1111aaaa"),
                        new UpstreamKeyCredential(102L, "acct-beta", "sk-2222bbbb")
                )
        );
        Map<String, Object> body = Map.of("model", "gpt-5", "messages", List.of(Map.of("role", "user", "content", "hi")));

        var first = factory.buildChatCompletionRequestWithKey(model, body, false);
        var second = factory.buildChatCompletionRequestWithKey(model, body, true);
        assertNotNull(first);
        assertNotNull(second);
        assertEquals(101L, first.providerKeyId());
        assertEquals("acct-alpha", first.providerKeyName());
        assertEquals(102L, second.providerKeyId());
        assertEquals("acct-beta", second.providerKeyName());
    }

    @Test
    void dashboardServiceAggregatesWindowsMergesProviderModelsAndFillsTrend() {
        ConfigSnapshotStore snapshotStore = mock(ConfigSnapshotStore.class);
        RateLimiterFacade rateLimiterFacade = mock(RateLimiterFacade.class);
        PendingRequestRegistry registry = mock(PendingRequestRegistry.class);
        UsageRecordMapper usageRecordMapper = mock(UsageRecordMapper.class);

        ModelPolicy gpt5 = new ModelPolicy(
                10L, "gpt-5", 1L, "OpenAI", "https://api.openai.com/v1", true, "gpt-5",
                10L, null, null, 4096L, 60L, 5L, 30L,
                new BigDecimal("1.250000"), new BigDecimal("0.125000"), new BigDecimal("10.000000"),
                "active",
                List.of("sk-1111aaaa"),
                List.of(new UpstreamKeyCredential(101L, "acct-alpha", "sk-1111aaaa"))
        );
        ModelPolicy idleClaude = new ModelPolicy(
                11L, "claude-4", 2L, "Anthropic", "https://api.anthropic.com/v1", true, "claude-4",
                10L, null, null, 4096L, 60L, 5L, 30L,
                new BigDecimal("3.000000"), new BigDecimal("0.300000"), new BigDecimal("15.000000"),
                "active",
                List.of("sk-anth-1111"),
                List.of(new UpstreamKeyCredential(201L, "anth-main", "sk-anth-1111"))
        );
        GatewayConfigSnapshot snap = new GatewayConfigSnapshot(
                Map.of(), Map.of(), Map.of(),
                Map.of("gpt-5", gpt5, "claude-4", idleClaude),
                Map.of(10L, gpt5, 11L, idleClaude),
                Map.of(), List.of(),
                Map.of(101L, new ProviderKeyMeta(101L, 1L, "acct-alpha", "****aaaa", "active")),
                Map.of(), new BigDecimal("500"), "", "http://grafana.local/d/shoebill-account-quota?kiosk",
                600L, 60L, 100L, 600L, 10L, "fp", 1L
        );
        when(snapshotStore.get()).thenReturn(snap);

        ProviderModelWindowAggRow keyRow = new ProviderModelWindowAggRow();
        keyRow.setProviderId(1L);
        keyRow.setProviderKeyId(101L);
        keyRow.setProviderKeyName("acct-alpha");
        keyRow.setModelId(10L);
        keyRow.setModelCode("gpt-5");
        keyRow.setRequests5h(3L);
        keyRow.setInputTokens5h(1000L);
        keyRow.setCachedInputTokens5h(400L);
        keyRow.setOutputTokens5h(200L);
        keyRow.setCostUsd5h(new BigDecimal("0.050000"));
        keyRow.setRequests1w(10L);
        keyRow.setInputTokens1w(5000L);
        keyRow.setCachedInputTokens1w(2500L);
        keyRow.setOutputTokens1w(1000L);
        keyRow.setCostUsd1w(new BigDecimal("0.250000"));
        keyRow.setRequests1m(20L);
        keyRow.setInputTokens1m(10000L);
        keyRow.setCachedInputTokens1m(5000L);
        keyRow.setOutputTokens1m(2000L);
        keyRow.setCostUsd1m(new BigDecimal("0.500000"));

        ProviderModelWindowAggRow legacyRow = new ProviderModelWindowAggRow();
        legacyRow.setProviderId(1L);
        legacyRow.setProviderKeyId(null);
        legacyRow.setProviderKeyName(null);
        legacyRow.setModelId(10L);
        legacyRow.setModelCode("gpt-5");
        legacyRow.setRequests5h(0L);
        legacyRow.setInputTokens5h(0L);
        legacyRow.setCachedInputTokens5h(0L);
        legacyRow.setOutputTokens5h(0L);
        legacyRow.setCostUsd5h(BigDecimal.ZERO);
        legacyRow.setRequests1w(0L);
        legacyRow.setInputTokens1w(0L);
        legacyRow.setCachedInputTokens1w(0L);
        legacyRow.setOutputTokens1w(0L);
        legacyRow.setCostUsd1w(BigDecimal.ZERO);
        legacyRow.setRequests1m(5L);
        legacyRow.setInputTokens1m(2000L);
        legacyRow.setCachedInputTokens1m(0L);
        legacyRow.setOutputTokens1m(500L);
        legacyRow.setCostUsd1m(new BigDecimal("0.100000"));

        when(usageRecordMapper.selectProviderModelWindowStats(any(), any(), any(), any(), any(), any()))
                .thenReturn(List.of(keyRow, legacyRow));

        AccountQuotaTrendAggRow tRow = new AccountQuotaTrendAggRow();
        tRow.setBucketIndex(2L);
        tRow.setRequestCount(3L);
        tRow.setInputTokens(1000L);
        tRow.setCachedInputTokens(400L);
        tRow.setOutputTokens(200L);
        tRow.setCostUsd(new BigDecimal("0.050000"));
        when(usageRecordMapper.selectAccountQuotaTrend(any(), anyLong(), any(), any(), any()))
                .thenReturn(List.of(tRow));

        DashboardService service = new DashboardService(snapshotStore, rateLimiterFacade, registry, usageRecordMapper);
        AccountQuotaDashboardResponse resp = service.getAccountQuotaDashboard(null, null, null, "5h");

        assertEquals("http://grafana.local/d/shoebill-account-quota?kiosk", resp.grafanaQuotaEmbedUrl());
        assertEquals("5h", resp.activeWindow());
        assertEquals(0, new BigDecimal("0.05").compareTo(resp.summary5h().costUsd()));
        assertEquals(0, new BigDecimal("0.6").compareTo(resp.summary1m().costUsd()));
        assertEquals(14500L, resp.summary1m().totalTokens());
        assertEquals(25L, resp.summary1m().requestCount());
        assertEquals(2, resp.providerModels().size());
        assertEquals("gpt-5", resp.providerModels().get(0).modelCode());
        assertEquals(2, resp.providerKeyModels().size());
        assertEquals("acct-alpha", resp.providerKeyModels().get(0).providerKeyName());
        assertEquals("****aaaa", resp.providerKeyModels().get(0).providerKeyMask());
        assertEquals("历史记录（未关联 Key）", resp.providerKeyModels().get(1).providerKeyName());
        assertEquals(15, resp.trend().size());
        assertEquals(400L, resp.trend().get(2).cachedInputTokens());
        assertEquals(600L, resp.trend().get(2).uncachedInputTokens());
        assertEquals("现在", resp.trend().get(14).label());
    }

    @Test
    void validatorValidatesQuotaEmbedUrlAndProviderKeyName() {
        AdminRequestValidator validator = new AdminRequestValidator();

        validator.validateSettingUpdate(new SettingsUpdateReq(
                null, null, "http://grafana.internal:3000/d/shoebill-account-quota?kiosk",
                null, null, null, null, null));
        validator.validateSettingUpdate(new SettingsUpdateReq(
                null, null, "", null, null, null, null, null));
        assertThrows(BizException.class, () -> validator.validateSettingUpdate(new SettingsUpdateReq(
                null, null, "ftp://bad.url", null, null, null, null, null)));

        validator.validateProviderKeyCreate(new ProviderKeyCreateReq("sk-valid-12345678", "openai-acct-1"));
        validator.validateProviderKeyCreate(new ProviderKeyCreateReq("sk-valid-12345678", null));
        String tooLongName = "a".repeat(65);
        assertThrows(BizException.class, () ->
                validator.validateProviderKeyCreate(new ProviderKeyCreateReq("sk-valid-12345678", tooLongName)));
    }
}
