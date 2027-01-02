package com.shoebill;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.shoebill.consumption.dto.TokenUsageRecorded;
import com.shoebill.consumption.dto.TokenUsageRecorded.AttemptUsage;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.ConsumptionAnalyticsResponse;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.ReconcileReq;
import com.shoebill.consumption.internal.mapper.ConsumptionSettlementMapper;
import com.shoebill.consumption.internal.mapper.UsageRecordMapper;
import com.shoebill.consumption.internal.mapper.entity.ConsumptionDimensionAggRow;
import com.shoebill.consumption.internal.mapper.entity.ConsumptionSettlementRow;
import com.shoebill.consumption.internal.mapper.entity.UsageRecordRow;
import com.shoebill.consumption.internal.service.ConsumptionAnalyticsService;
import com.shoebill.consumption.internal.service.ConsumptionEventListener;
import com.shoebill.consumption.internal.service.UserBudgetService;
import com.shoebill.consumption.internal.service.UserBudgetService.BudgetLuaResult;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierPricing;
import com.shoebill.supplier.api.SupplierSettlementApi;
import com.shoebill.supplier.dto.SupplierSettlementResult;
import com.shoebill.supplier.dto.BillingMode;
import com.shoebill.supplier.internal.mapper.ProviderKeyMapper;
import com.shoebill.supplier.internal.mapper.ProviderMapper;
import com.shoebill.supplier.internal.mapper.SupplierBalanceLedgerMapper;
import com.shoebill.supplier.internal.mapper.entity.SupplierBalanceLedgerRow;
import com.shoebill.supplier.internal.service.SupplierBalanceService;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;

class ConsumptionSettlementAndAnalyticsCoreTest {

    @Test
    void consumptionListenerLocksInitialPriceIdempotentlyAndHandlesSubscriptionAndPendingReconcile() {
        Map<String, ConsumptionSettlementRow> settlementStore = new HashMap<>();
        ConsumptionSettlementMapper settlementMapper = mock(ConsumptionSettlementMapper.class);
        when(settlementMapper.selectBySettlementKey(any())).thenAnswer(inv -> settlementStore.get(inv.getArgument(0)));
        when(settlementMapper.insertIgnore(any())).thenAnswer(inv -> {
            ConsumptionSettlementRow row = inv.getArgument(0);
            settlementStore.putIfAbsent(row.getSettlementKey(), row);
            return 1;
        });
        when(settlementMapper.updateSettlementResult(any())).thenAnswer(inv -> {
            ConsumptionSettlementRow row = inv.getArgument(0);
            settlementStore.put(row.getSettlementKey(), row);
            return 1;
        });

        Map<String, UsageRecordRow> recordStore = new HashMap<>();
        UsageRecordMapper usageRecordMapper = mock(UsageRecordMapper.class);
        when(usageRecordMapper.selectByRequestId(any())).thenAnswer(inv -> recordStore.get(inv.getArgument(0)));
        when(usageRecordMapper.insertIgnore(any())).thenAnswer(inv -> {
            UsageRecordRow r = inv.getArgument(0);
            recordStore.putIfAbsent(r.getRequestId(), r);
            return 1;
        });

        SupplierCatalogApi catalogApi = mock(SupplierCatalogApi.class);
        // Price before change: $2/1M in, $0.5/1M cached, $8/1M out, multiplier 1.5
        when(catalogApi.getPricing(10L)).thenReturn(Optional.of(new SupplierPricing(
                1L, "sup_sub", 10L, "claude-4", BillingMode.SUBSCRIPTION,
                new BigDecimal("2.000000"), new BigDecimal("0.500000"), new BigDecimal("8.000000"),
                new BigDecimal("1.500000")
        )));

        SupplierSettlementApi supplierSettlementApi = mock(SupplierSettlementApi.class);
        when(supplierSettlementApi.settle(any())).thenReturn(new SupplierSettlementResult(
                "SUBSCRIPTION_RECORDED", "cs:req-1:att-1", BigDecimal.ZERO, null, BigDecimal.ZERO, false, 1L, false));

        UserBudgetService budgetService = mock(UserBudgetService.class);
        when(budgetService.settleAttempt(anyLong(), any(), any(), any(), any())).thenReturn(
                new BudgetLuaResult(true, 1_000_000L, 10_000L, 0L, 990_000L, 1L, 1L, 0L, false, 1));

        ConsumptionEventListener listener = new ConsumptionEventListener(
                settlementMapper, usageRecordMapper, catalogApi, supplierSettlementApi, budgetService);

        TokenUsageRecorded evt1 = new TokenUsageRecorded(
                "evt-1", "req-1", "claude-4", "AUTO_MODEL",
                101L, "usr_1", "alice", 201L, "key_1", "sb-sk", 1L, "default", "默认组",
                "high", "direct_allow", null, null, 200, null, 0L, 250L, null, true, "gw-1",
                LocalDateTime.now(), LocalDateTime.now(),
                List.of(new AttemptUsage(
                        "att-1", 1, 1L, "sup_sub", "SubProvider", true, 10L, "claude-4",
                        501L, "acc_oauth_1", "oauth-1", "acc_oauth_1", "SUBSCRIPTION",
                        true, "SUCCEEDED", null, 200,
                        1000L, 400L, 200L, "ures-1", "sres-1", true,
                        LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now()
                ))
        );

        listener.onTokenUsageRecorded(evt1);

        // Verify locked price & multiplier persisted:
        // API cost = (600*2 + 400*0.5 + 200*8)/1e6 = (1200 + 200 + 1600)/1e6 = 0.003000
        // User cost = 0.003000 * 1.5 = 0.004500
        ConsumptionSettlementRow locked = settlementStore.get("cs:req-1:att-1");
        assertEquals(0, new BigDecimal("0.003000").compareTo(locked.getApiCostUsd()));
        assertEquals(0, new BigDecimal("0.004500").compareTo(locked.getUserCostUsd()));
        assertEquals("SETTLED", locked.getSettlementStatus());
        assertEquals(0, new BigDecimal("0.004500").compareTo(recordStore.get("req-1").getCostUsd()));

        // Change price mid-flight -> replay SAME TokenUsageRecorded MUST NOT re-deduct or recompute!
        when(catalogApi.getPricing(10L)).thenReturn(Optional.of(new SupplierPricing(
                1L, "sup_sub", 10L, "claude-4", BillingMode.SUBSCRIPTION,
                new BigDecimal("99.000000"), new BigDecimal("99.000000"), new BigDecimal("99.000000"),
                new BigDecimal("5.000000")
        )));
        listener.onTokenUsageRecorded(evt1);
        verify(supplierSettlementApi, times(1)).settle(any());
        verify(budgetService, times(1)).settleAttempt(anyLong(), any(), any(), any(), any());

        // Unknown-fee attempt -> MUST store PENDING_RECONCILE and NEVER release reservations or deduct!
        TokenUsageRecorded evtUnknown = new TokenUsageRecorded(
                "evt-2", "req-2", "claude-4", "AUTO_MODEL",
                101L, "usr_1", "alice", 201L, "key_1", "sb-sk", 1L, "default", "默认组",
                null, "rejected", "upstream_error", null, 502, "300002", 0L, 100L, null, false, "gw-1",
                LocalDateTime.now(), LocalDateTime.now(),
                List.of(new AttemptUsage(
                        "att-2", 1, 1L, "sup_sub", "SubProvider", true, 10L, "claude-4",
                        501L, "acc_oauth_1", "oauth-1", "acc_oauth_1", "SUBSCRIPTION",
                        true, "FAILED_POST_FIRST_TOKEN", "CONNECT_OR_STREAM_ABORT", 502,
                        0L, 0L, 0L, "ures-2", "sres-2", false,
                        LocalDateTime.now(), LocalDateTime.now(), LocalDateTime.now()
                ))
        );
        listener.onTokenUsageRecorded(evtUnknown);
        assertEquals("PENDING_RECONCILE", settlementStore.get("cs:req-2:att-2").getSettlementStatus());
        assertEquals("PENDING_RECONCILE", recordStore.get("req-2").getSettlementStatus());
        verify(supplierSettlementApi, never()).releaseUnusedReservation(any(), any());

        // Manual reconcile confirms actual tokens and settles using the LOCKED pricing snapshot
        ConsumptionAnalyticsService analytics = new ConsumptionAnalyticsService(
                usageRecordMapper, settlementMapper, catalogApi, supplierSettlementApi,
                budgetService, mock(SettingsApi.class));
        var reconciled = analytics.reconcileSettlement("cs:req-2:att-2", new ReconcileReq(1000L, 0L, 0L, "Vendor billed"));
        assertEquals("SETTLED", reconciled.settlementStatus());
        assertEquals(0, new BigDecimal("0.099000").compareTo(reconciled.apiCostUsd()));
    }

    @Test
    void supplierBalanceLedgerConsumerIsIdempotentAndMonotonic() throws Exception {
        ProviderMapper providerMapper = mock(ProviderMapper.class);
        ProviderKeyMapper providerKeyMapper = mock(ProviderKeyMapper.class);
        SupplierBalanceLedgerMapper ledgerMapper = mock(SupplierBalanceLedgerMapper.class);

        SupplierBalanceService svc = new SupplierBalanceService(
                mock(RedissonClient.class), providerMapper, providerKeyMapper,
                ledgerMapper, TestFixtures.defaultProperties(), new ObjectMapper()
        );

        String subMsg = """
                {"settlementKey":"cs:req1:att1","requestId":"req1","attemptId":"att1",
                 "providerId":1,"accountId":501,"balanceScopeCode":"acc_501",
                 "ledgerType":"SUBSCRIPTION_USAGE","apiCostUsd":"0.003000","userCostUsd":"0.004500",
                 "deltaMicro":0,"balanceAfterMicro":-1,"overageMicro":0,"ledgerSeq":1,"remark":"sub"}
                """;
        when(ledgerMapper.insertIgnore(any())).thenReturn(1).thenReturn(0);
        svc.processLedgerJson(subMsg);
        svc.processLedgerJson(subMsg); // Duplicate MQ delivery

        // Subscription usage increments local_spent_usd ONLY ONCE when insertIgnore returns 1, NEVER touches providers.balance_usd
        verify(providerKeyMapper, times(1)).addLocalSpentUsd(501L, new BigDecimal("0.004500"));
        verify(providerMapper, never()).updateBalanceSnapshot(any(), any(), any(), any(), any());

        String apiMsg = """
                {"settlementKey":"cs:req2:att1","requestId":"req2","attemptId":"att1",
                 "providerId":2,"accountId":502,"balanceScopeCode":"sup_2",
                 "ledgerType":"API_SETTLE","apiCostUsd":"0.500000","userCostUsd":"0.500000",
                 "deltaMicro":-500000,"balanceAfterMicro":500000,"overageMicro":0,"ledgerSeq":3,"remark":"api"}
                """;
        when(ledgerMapper.insertIgnore(argThat((SupplierBalanceLedgerRow r) -> "cs:req2:att1".equals(r.getSettlementKey()))))
                .thenReturn(1);
        svc.processLedgerJson(apiMsg);
        verify(providerMapper, times(1)).updateBalanceSnapshot(
                2L, new BigDecimal("0.500000"), new BigDecimal("0.000000"), 3L, 0);
    }

    @Test
    void consumptionAnalyticsComputesEqualLengthPeriodOverPeriodDelta() {
        UsageRecordMapper usageRecordMapper = mock(UsageRecordMapper.class);
        ConsumptionDimensionAggRow cur = new ConsumptionDimensionAggRow();
        cur.setRequestCount(15L);
        cur.setTotalInputTokens(3000L);
        cur.setCachedInputTokens(1000L);
        cur.setTotalOutputTokens(600L);
        cur.setApiCostUsd(new BigDecimal("0.150000"));
        cur.setUserCostUsd(new BigDecimal("0.150000"));

        ConsumptionDimensionAggRow prev = new ConsumptionDimensionAggRow();
        prev.setRequestCount(10L);
        prev.setTotalInputTokens(2000L);
        prev.setCachedInputTokens(500L);
        prev.setTotalOutputTokens(400L);
        prev.setApiCostUsd(new BigDecimal("0.100000"));
        prev.setUserCostUsd(new BigDecimal("0.100000"));

        when(usageRecordMapper.aggregateAnalyticsSummary(any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(cur, prev);

        ConsumptionAnalyticsService svc = new ConsumptionAnalyticsService(
                usageRecordMapper,
                mock(ConsumptionSettlementMapper.class),
                mock(SupplierCatalogApi.class),
                mock(SupplierSettlementApi.class),
                mock(UserBudgetService.class),
                mock(SettingsApi.class)
        );
        ConsumptionAnalyticsResponse resp = svc.queryAnalytics(
                "2027-01-01 00:00:00", "2027-01-01 12:00:00",
                null, null, null, null, null, null);
        assertEquals("2026-12-31 12:00:00", resp.previousStartTime());
        assertEquals("2027-01-01 00:00:00", resp.previousEndTime());
        assertEquals("+50.0%", resp.requestDeltaPercent());
        assertEquals("+50.0%", resp.costDeltaPercent());
    }
}
