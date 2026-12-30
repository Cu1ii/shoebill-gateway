package com.shoebill.gateway.admin;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.gateway.admin.AdminDtos.DashboardKpiSummary;
import com.shoebill.gateway.admin.AdminDtos.DashboardTrendPoint;
import com.shoebill.gateway.admin.AdminDtos.ModelConfigDto;
import com.shoebill.gateway.admin.AdminDtos.UserItemDto;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import com.shoebill.gateway.web.ApiErrorResponse;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

class AdminContractCoreTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void jacksonContractPreservesNullableAdminFieldsAndOmitsErrorNullsAndType() throws Exception {
        ModelConfigDto model = new ModelConfigDto(
                1L, "gpt-4o", "gpt-4o-2024", 1L, "openai", true,
                20L, null, null, 5L, 4096L, 600L, 60L,
                new BigDecimal("2.5"), new BigDecimal("1.25"), new BigDecimal("10"),
                "1.00", "active"
        );
        JsonNode modelJson = objectMapper.readTree(objectMapper.writeValueAsString(model));
        assertTrue(modelJson.has("totalRpm"));
        assertTrue(modelJson.get("totalRpm").isNull());
        assertTrue(modelJson.has("totalTpm"));
        assertTrue(modelJson.get("totalTpm").isNull());
        assertEquals(0, new BigDecimal("2.5").compareTo(modelJson.get("inputPricePerMillion").decimalValue()));
        assertEquals(0, new BigDecimal("1.25").compareTo(modelJson.get("cachedInputPricePerMillion").decimalValue()));
        assertEquals(0, new BigDecimal("10").compareTo(modelJson.get("outputPricePerMillion").decimalValue()));

        UserItemDto user = new UserItemDto(
                1L, "alice", 1L, "默认组", "active", "5h", null,
                BigDecimal.ZERO, "2026-12-29 12:00:00", "2026-12-29 17:00:00", List.of()
        );
        JsonNode userJson = objectMapper.readTree(objectMapper.writeValueAsString(user));
        assertTrue(userJson.has("quotaLimit"));
        assertTrue(userJson.get("quotaLimit").isNull());

        JsonNode err401 = objectMapper.readTree(
                objectMapper.writeValueAsString(ApiErrorResponse.of("100002", "Unauthorized"))
        );
        JsonNode errDetail = err401.get("error");
        assertEquals("100002", errDetail.get("code").asText());
        assertEquals("Unauthorized", errDetail.get("message").asText());
        assertFalse(errDetail.has("type"));
        assertFalse(errDetail.has("remaining_quota_usd"));
        assertFalse(errDetail.has("reset_time"));

        JsonNode errQuota = objectMapper.readTree(
                objectMapper.writeValueAsString(
                        ApiErrorResponse.insufficientQuota("100005", "Quota exceeded", BigDecimal.ZERO, "2026-12-29 17:00:00")
                )
        );
        JsonNode quotaDetail = errQuota.get("error");
        assertFalse(quotaDetail.has("type"));
        assertEquals(0, BigDecimal.ZERO.compareTo(quotaDetail.get("remaining_quota_usd").decimalValue()));
        assertEquals("2026-12-29 17:00:00", quotaDetail.get("reset_time").asText());
    }

    @Test
    void dashboardWindowBucketingAndDeltaPercentUseBigDecimalPrecision() {
        DashboardService service = new DashboardService(null, null, null, null);
        LocalDateTime now = LocalDateTime.of(2026, 12, 29, 13, 0, 0);

        for (String win : List.of("5m", "1h", "6h", "24h")) {
            DashboardService.WindowSpec spec = DashboardService.resolveWindow(win);
            UsageRecordRow r = new UsageRecordRow();
            r.setCreateTime(now.minusSeconds(10));
            r.setDisposition("direct_allow");
            r.setIsSuccess(1);
            r.setExecDurationMs(1200L);

            List<DashboardTrendPoint> trend = service.computeTrend(List.of(r), now, spec);
            assertEquals(12, trend.size());
            assertEquals("现在", trend.get(11).label());
            assertEquals(1L, trend.get(11).directAllow());
        }

        DashboardService.WindowSpec spec5m = DashboardService.resolveWindow("5m");
        UsageRecordRow r1 = new UsageRecordRow();
        r1.setDisposition("direct_allow");
        r1.setIsSuccess(1);
        r1.setInputTokens(1000L);
        r1.setCachedInputTokens(500L);
        r1.setCostUsd(new BigDecimal("0.004372"));
        UsageRecordRow r2 = new UsageRecordRow();
        r2.setDisposition("direct_allow");
        r2.setIsSuccess(1);
        r2.setInputTokens(1000L);
        r2.setCachedInputTokens(250L);
        r2.setCostUsd(new BigDecimal("0.001234"));
        DashboardKpiSummary kpi = service.computeKpis(List.of(r1, r2, r1), 2L, spec5m);
        assertEquals("0.0", kpi.requestsPerSecond());
        assertEquals("+50.0%", kpi.deltaPercent());
        assertEquals(3000L, kpi.totalPromptTokens());
        assertEquals(1250L, kpi.totalCachedPromptTokens());
        assertEquals("41.7%", kpi.cacheHitRate());
        assertEquals(new BigDecimal("0.009978"), kpi.totalCostUsd());
        assertEquals("+0.0%", DashboardService.computeDeltaPercent(0L, 0L));
        assertEquals("+100.0%", DashboardService.computeDeltaPercent(5L, 0L));
        assertEquals("-25.0%", DashboardService.computeDeltaPercent(3L, 4L));
    }

    @Test
    void apiKeyPrefixFitsSchemaColumnAndMatchesMaskFormat() {
        String hex = "0123456789abcdef0123456789abcdef0123456789abcdef";
        String keyPrefix = "sb-sk-" + hex.substring(0, 4) + "..." + hex.substring(hex.length() - 4);
        assertEquals("sb-sk-0123...cdef", keyPrefix);
        assertEquals(17, keyPrefix.length());
        assertTrue(keyPrefix.length() <= 32);
    }

    @Test
    void adminServiceEffectiveQuotaWindowRollsOverAcrossPeriods() {
        LocalDateTime start = LocalDateTime.of(2026, 12, 1, 10, 0, 0);

        // Within current 5h window -> no rollover
        AdminService.EffectiveQuotaWindow active5h =
                AdminService.resolveEffectiveWindow(start, "5h", start.plusHours(4).plusMinutes(59));
        assertFalse(active5h.rolledOver());
        assertEquals(start, active5h.windowStart());
        assertEquals(start.plusHours(5), active5h.nextResetTime());

        // Exact boundary (start + 5h) -> rolls over 1 window
        AdminService.EffectiveQuotaWindow exact5h =
                AdminService.resolveEffectiveWindow(start, "5h", start.plusHours(5));
        assertTrue(exact5h.rolledOver());
        assertEquals(start.plusHours(5), exact5h.windowStart());
        assertEquals(start.plusHours(10), exact5h.nextResetTime());

        // Multi-window jump for 1w (16 days passed -> 2 windows = 14 days)
        AdminService.EffectiveQuotaWindow rolled1w =
                AdminService.resolveEffectiveWindow(start, "1w", start.plusDays(16));
        assertTrue(rolled1w.rolledOver());
        assertEquals(start.plusDays(14), rolled1w.windowStart());
        assertEquals(start.plusDays(21), rolled1w.nextResetTime());

        // 1m window (30 days)
        AdminService.EffectiveQuotaWindow rolled1m =
                AdminService.resolveEffectiveWindow(start, "1m", start.plusDays(35));
        assertTrue(rolled1m.rolledOver());
        assertEquals(start.plusDays(30), rolled1m.windowStart());
        assertEquals(start.plusDays(60), rolled1m.nextResetTime());
    }
}
