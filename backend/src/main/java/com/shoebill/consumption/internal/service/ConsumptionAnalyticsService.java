package com.shoebill.consumption.internal.service;

import com.shoebill.common.config.GatewayErrorCodes;
import com.shoebill.common.util.TimeFormats;
import com.shoebill.common.web.BizException;
import com.shoebill.consumption.api.ConsumptionQueryApi;
import com.shoebill.consumption.api.PricingCalculator;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.AccountQuotaDashboardResponse;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.AccountQuotaTrendPoint;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.AccountQuotaWindowSummary;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.AttemptSettlementDto;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.ConsumptionAnalyticsResponse;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.ConsumptionPeriodSummaryDto;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.ProviderKeyModelQuotaRow;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.ProviderModelQuotaRow;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.ReconcileReq;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.UsageRecordDto;
import com.shoebill.consumption.internal.admin.ConsumptionDtos.UsageRecordsPageDto;
import com.shoebill.consumption.internal.mapper.ConsumptionSettlementMapper;
import com.shoebill.consumption.internal.mapper.UsageRecordMapper;
import com.shoebill.consumption.internal.mapper.entity.AccountQuotaTrendAggRow;
import com.shoebill.consumption.internal.mapper.entity.ConsumptionDimensionAggRow;
import com.shoebill.consumption.internal.mapper.entity.ConsumptionSettlementRow;
import com.shoebill.consumption.internal.mapper.entity.ProviderModelWindowAggRow;
import com.shoebill.consumption.internal.mapper.entity.UsageRecordQuery;
import com.shoebill.consumption.internal.mapper.entity.UsageRecordRow;
import com.shoebill.consumption.internal.service.UserBudgetService.BudgetLuaResult;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.dto.ProviderAccountSummary;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierModelView;
import com.shoebill.supplier.api.SupplierSettlementApi;
import com.shoebill.supplier.dto.SupplierSettlementCommand;
import com.shoebill.supplier.dto.SupplierSettlementResult;
import com.shoebill.supplier.dto.BillingMode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 消费查询与统计分析服务：
 * <ul>
 *   <li>提供近期记录摘要及多条件用量明细分页查询、单次请求的尝试级结算明细查询；</li>
 *   <li>提供消费多维聚合分析（默认最近 24 小时，与前一等长周期对比请求数与用户成本变化），
 *       金额汇总保留 6 位小数；</li>
 *   <li>提供账号配额看板，汇总供应商/账号模型在 5h、1w、1m 窗口的用量与费用，并生成固定 24 个桶的趋势数据；</li>
 *   <li>提供待对账（PENDING_RECONCILE）记录查询与人工对账：重算 API 成本与用户成本，
 *       联动供应商账户及用户预算结算，最终状态按是否产生超额标记为 OVERAGE 或 SETTLED。</li>
 * </ul>
 */
@Service
public class ConsumptionAnalyticsService implements ConsumptionQueryApi {

    private static final int TREND_BUCKETS = 24;

    private final UsageRecordMapper usageRecordMapper;
    private final ConsumptionSettlementMapper settlementMapper;
    private final SupplierCatalogApi supplierCatalogApi;
    private final SupplierSettlementApi supplierSettlementApi;
    private final UserBudgetService userBudgetService;
    private final SettingsApi settingsApi;

    public ConsumptionAnalyticsService(
            UsageRecordMapper usageRecordMapper,
            ConsumptionSettlementMapper settlementMapper,
            SupplierCatalogApi supplierCatalogApi,
            SupplierSettlementApi supplierSettlementApi,
            UserBudgetService userBudgetService,
            SettingsApi settingsApi
    ) {
        this.usageRecordMapper = usageRecordMapper;
        this.settlementMapper = settlementMapper;
        this.supplierCatalogApi = supplierCatalogApi;
        this.supplierSettlementApi = supplierSettlementApi;
        this.userBudgetService = userBudgetService;
        this.settingsApi = settingsApi;
    }

    @Override
    public List<RecordSummaryRow> queryRecentRecordsForWindow(
            String startTime,
            String endTime,
            Long modelId,
            Long groupId,
            int limit
    ) {
        UsageRecordQuery query = new UsageRecordQuery();
        query.setStartTime(TimeFormats.parse(startTime));
        query.setEndTime(TimeFormats.parse(endTime));
        query.setModelId(modelId);
        query.setGroupId(groupId);
        query.setOffset(0);
        query.setPageSize(Math.max(1, Math.min(20_000, limit)));
        List<UsageRecordRow> rows = usageRecordMapper.selectPageByQuery(query);
        if (rows == null) {
            return List.of();
        }
        return rows.stream()
                .map(r -> new RecordSummaryRow(
                        TimeFormats.format(r.getCreateTime()),
                        r.getDisposition(),
                        r.getRejectReason(),
                        r.getIsSuccess() != null && r.getIsSuccess() == 1,
                        r.getExecDurationMs() == null ? 0L : r.getExecDurationMs(),
                        r.getInputTokens() == null ? 0L : r.getInputTokens(),
                        r.getCachedInputTokens() == null ? 0L : r.getCachedInputTokens(),
                        r.getOutputTokens() == null ? 0L : r.getOutputTokens(),
                        r.getCostUsd() == null ? PricingCalculator.ZERO_USD : r.getCostUsd()
                ))
                .toList();
    }

    public UsageRecordsPageDto queryRecords(
            int page,
            int pageSize,
            String startTime,
            String endTime,
            Long userId,
            Long apiKeyId,
            Long groupId,
            Long modelId,
            String disposition,
            String rejectReason,
            String triggerCondition,
            String reasoningEffort,
            String search
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(100, pageSize));
        UsageRecordQuery q = new UsageRecordQuery();
        q.setStartTime(TimeFormats.parse(startTime));
        q.setEndTime(TimeFormats.parse(endTime));
        q.setUserId(userId);
        q.setApiKeyId(apiKeyId);
        q.setGroupId(groupId);
        q.setModelId(modelId);
        q.setDisposition(blankToNull(disposition));
        q.setRejectReason(blankToNull(rejectReason));
        q.setTriggerCondition(blankToNull(triggerCondition));
        q.setReasoningEffort(blankToNull(reasoningEffort));
        q.setSearch(blankToNull(search));
        q.setOffset((safePage - 1) * safeSize);
        q.setPageSize(safeSize);

        long total = usageRecordMapper.countByQuery(q);
        List<UsageRecordRow> rows = usageRecordMapper.selectPageByQuery(q);
        List<UsageRecordDto> items = rows == null ? List.of() : rows.stream().map(this::toUsageRecordDto).toList();
        return new UsageRecordsPageDto(items, total, safePage, safeSize);
    }

    public List<AttemptSettlementDto> listRequestAttempts(String requestId) {
        List<ConsumptionSettlementRow> rows = settlementMapper.selectByRequestId(requestId);
        return rows == null ? List.of() : rows.stream().map(this::toAttemptDto).toList();
    }

    /** 查询待对账结算记录，limit 约束在 1~200 之间。 */
    public List<AttemptSettlementDto> listPendingReconcile(int limit) {
        List<ConsumptionSettlementRow> rows = settlementMapper.selectPendingReconcile(Math.max(1, Math.min(200, limit)));
        return rows == null ? List.of() : rows.stream().map(this::toAttemptDto).toList();
    }

    /**
     * 人工对账核销：仅处理 PENDING_RECONCILE 记录，可用请求中的非空 Token 覆盖原值（负数归零），
     * 按原价格快照与倍率重算费用并完成供应商和用户侧结算。
     */
    public AttemptSettlementDto reconcileSettlement(String settlementKey, ReconcileReq req) {
        ConsumptionSettlementRow row = settlementMapper.selectBySettlementKey(settlementKey);
        if (row == null) {
            throw new BizException(404, GatewayErrorCodes.TARGET_NOT_FOUND, "结算明细不存在");
        }
        if (!"PENDING_RECONCILE".equals(row.getSettlementStatus())) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "当前状态无需核销: " + row.getSettlementStatus());
        }
        long inTok = req != null && req.inputTokens() != null ? Math.max(0L, req.inputTokens()) : safeLong(row.getInputTokens());
        long cachedTok = req != null && req.cachedInputTokens() != null ? Math.max(0L, req.cachedInputTokens()) : safeLong(row.getCachedInputTokens());
        long outTok = req != null && req.outputTokens() != null ? Math.max(0L, req.outputTokens()) : safeLong(row.getOutputTokens());

        BigDecimal apiCost = PricingCalculator.calculateBaseApiCostUsd(
                inTok, cachedTok, outTok,
                row.getInputPricePerMillion(),
                row.getCachedInputPricePerMillion(),
                row.getOutputPricePerMillion()
        );
        BigDecimal userCost = PricingCalculator.calculateUserCostUsd(apiCost, row.getPriceMultiplier());
        BigDecimal overage = PricingCalculator.ZERO_USD;
        boolean hasOverage = false;

        if (row.getSupplierId() != null && row.getAccountId() != null) {
            BillingMode bMode = BillingMode.fromRaw(row.getSupplierType());
            SupplierSettlementResult sRes = supplierSettlementApi.settle(new SupplierSettlementCommand(
                    row.getSettlementKey(),
                    row.getRequestId(),
                    row.getAttemptId(),
                    row.getSupplierId(),
                    row.getSupplierCode(),
                    row.getAccountId(),
                    row.getAccountCode(),
                    row.getSupplierCode(),
                    bMode,
                    row.getSupplierReservationId(),
                    apiCost,
                    userCost,
                    inTok,
                    cachedTok,
                    outTok
            ));
            if (sRes.overageUsd() != null && sRes.overageUsd().compareTo(BigDecimal.ZERO) > 0) {
                hasOverage = true;
                overage = overage.add(sRes.overageUsd());
            }
        }
        if (row.getUserId() != null && row.getUserId() > 0L) {
            BudgetLuaResult uRes = userBudgetService.settleAttempt(
                    row.getUserId(),
                    row.getUserReservationId(),
                    row.getSettlementKey(),
                    userCost,
                    row.getQuotaWindowStartTime()
            );
            if (uRes.overageMicro() > 0L) {
                hasOverage = true;
                overage = overage.add(PricingCalculator.microToUsd(uRes.overageMicro()));
            }
        }

        row.setInputTokens(inTok);
        row.setCachedInputTokens(cachedTok);
        row.setOutputTokens(outTok);
        row.setApiCostUsd(apiCost);
        row.setUserCostUsd(userCost);
        row.setOverageUsd(overage);
        row.setFeeKnown(1);
        row.setSettlementStatus(hasOverage ? "OVERAGE" : "SETTLED");
        row.setReconcileNote(req != null && req.note() != null ? req.note() : "人工核销完成");
        settlementMapper.updateSettlementResult(row);
        return toAttemptDto(row);
    }

    /** 按用户、API Key、分组、供应商、模型及处置结果聚合消费指标，并对比前一等长周期。 */
    public ConsumptionAnalyticsResponse queryAnalytics(
            String startTimeStr,
            String endTimeStr,
            Long userId,
            Long apiKeyId,
            Long groupId,
            Long providerId,
            Long modelId,
            String disposition
    ) {
        LocalDateTime now = TimeFormats.now();
        LocalDateTime endTime = TimeFormats.parse(endTimeStr);
        if (endTime == null) endTime = now;
        LocalDateTime startTime = TimeFormats.parse(startTimeStr);
        if (startTime == null) startTime = endTime.minusHours(24);
        if (!endTime.isAfter(startTime)) {
            throw new BizException(400, GatewayErrorCodes.ADMIN_INVALID_PARAM, "endTime 必须晚于 startTime");
        }
        Duration span = Duration.between(startTime, endTime);
        LocalDateTime prevEnd = startTime;
        LocalDateTime prevStart = prevEnd.minus(span);

        ConsumptionPeriodSummaryDto cur = toPeriodSummary(usageRecordMapper.aggregateAnalyticsSummary(
                startTime, endTime, userId, apiKeyId, groupId, providerId, modelId, blankToNull(disposition)));
        ConsumptionPeriodSummaryDto prev = toPeriodSummary(usageRecordMapper.aggregateAnalyticsSummary(
                prevStart, prevEnd, userId, apiKeyId, groupId, providerId, modelId, blankToNull(disposition)));

        return new ConsumptionAnalyticsResponse(
                TimeFormats.format(startTime),
                TimeFormats.format(endTime),
                TimeFormats.format(prevStart),
                TimeFormats.format(prevEnd),
                cur,
                prev,
                computeDeltaPercent(cur.requestCount(), prev.requestCount()),
                computeDeltaPercent(cur.userCostUsd(), prev.userCostUsd())
        );
    }

    /** 查询账号配额看板：window 支持 5h（默认）、1w、1m，趋势固定划分为 24 个时间桶。 */
    public AccountQuotaDashboardResponse getAccountQuotaDashboard(
            Long providerIdFilter,
            Long providerKeyIdFilter,
            Long modelIdFilter,
            String window
    ) {
        LocalDateTime now = TimeFormats.now();
        LocalDateTime since5h = now.minusHours(5);
        LocalDateTime since7d = now.minusDays(7);
        LocalDateTime since30d = now.minusDays(30);
        String activeWindow = (window == null || window.isBlank()) ? "5h" : window.trim();
        Duration dur = switch (activeWindow) {
            case "1w" -> Duration.ofDays(7);
            case "1m" -> Duration.ofDays(30);
            default -> Duration.ofHours(5);
        };
        long bucketSec = dur.toSeconds() / TREND_BUCKETS;
        DateTimeFormatter fmt = "5h".equals(activeWindow)
                ? DateTimeFormatter.ofPattern("HH:mm")
                : DateTimeFormatter.ofPattern("MM-dd HH:mm");
        LocalDateTime trendSince = now.minus(dur);

        Map<Long, SupplierModelView> modelById = new HashMap<>();
        for (SupplierModelView m : supplierCatalogApi.listAllModels()) {
            modelById.put(m.id(), m);
        }
        Map<Long, ProviderAccountSummary> accountById = new HashMap<>();
        for (ProviderAccountSummary acc : supplierCatalogApi.listAccountSummaries()) {
            accountById.put(acc.accountId(), acc);
        }

        List<ProviderModelWindowAggRow> pmRows = usageRecordMapper.aggregateProviderModelsWindow(
                since30d, since7d, since5h, providerIdFilter, modelIdFilter);
        List<ProviderModelWindowAggRow> pkRows = usageRecordMapper.aggregateProviderKeyModelsWindow(
                since30d, since7d, since5h, providerIdFilter, providerKeyIdFilter, modelIdFilter);
        List<AccountQuotaTrendAggRow> trendAgg = usageRecordMapper.aggregateAccountQuotaTrend(
                trendSince, bucketSec, providerIdFilter, providerKeyIdFilter, modelIdFilter);

        WindowAcc total5h = new WindowAcc();
        WindowAcc total1w = new WindowAcc();
        WindowAcc total1m = new WindowAcc();
        List<ProviderModelQuotaRow> providerModels = new ArrayList<>();
        if (pmRows != null) {
            for (ProviderModelWindowAggRow r : pmRows) {
                SupplierModelView mv = r.getModelId() == null ? null : modelById.get(r.getModelId());
                WindowAcc w5h = WindowAcc.from(r.getCostUsd5h(), r.getInputTokens5h(), r.getCachedInputTokens5h(), r.getOutputTokens5h(), r.getRequests5h());
                WindowAcc w1w = WindowAcc.from(r.getCostUsd1w(), r.getInputTokens1w(), r.getCachedInputTokens1w(), r.getOutputTokens1w(), r.getRequests1w());
                WindowAcc w1m = WindowAcc.from(r.getCostUsd1m(), r.getInputTokens1m(), r.getCachedInputTokens1m(), r.getOutputTokens1m(), r.getRequests1m());
                total5h.add(w5h);
                total1w.add(w1w);
                total1m.add(w1m);
                providerModels.add(new ProviderModelQuotaRow(
                        r.getProviderId() == null ? 0L : r.getProviderId(),
                        mv == null ? "供应商#" + r.getProviderId() : mv.supplierName(),
                        r.getModelId() == null ? 0L : r.getModelId(),
                        r.getModelCode() == null ? "" : r.getModelCode(),
                        mv == null ? "" : mv.upstreamModel(),
                        mv == null ? PricingCalculator.ZERO_USD : mv.inputPricePerMillion(),
                        mv == null ? PricingCalculator.ZERO_USD : mv.cachedInputPricePerMillion(),
                        mv == null ? PricingCalculator.ZERO_USD : mv.outputPricePerMillion(),
                        w5h.toSummary(),
                        w1w.toSummary(),
                        w1m.toSummary()
                ));
            }
        }

        List<ProviderKeyModelQuotaRow> providerKeyModels = new ArrayList<>();
        if (pkRows != null) {
            for (ProviderModelWindowAggRow r : pkRows) {
                SupplierModelView mv = r.getModelId() == null ? null : modelById.get(r.getModelId());
                ProviderAccountSummary acc = r.getProviderKeyId() == null ? null : accountById.get(r.getProviderKeyId());
                WindowAcc w5h = WindowAcc.from(r.getCostUsd5h(), r.getInputTokens5h(), r.getCachedInputTokens5h(), r.getOutputTokens5h(), r.getRequests5h());
                WindowAcc w1w = WindowAcc.from(r.getCostUsd1w(), r.getInputTokens1w(), r.getCachedInputTokens1w(), r.getOutputTokens1w(), r.getRequests1w());
                WindowAcc w1m = WindowAcc.from(r.getCostUsd1m(), r.getInputTokens1m(), r.getCachedInputTokens1m(), r.getOutputTokens1m(), r.getRequests1m());
                providerKeyModels.add(new ProviderKeyModelQuotaRow(
                        r.getProviderId() == null ? 0L : r.getProviderId(),
                        mv == null ? "供应商#" + r.getProviderId() : mv.supplierName(),
                        r.getProviderKeyId(),
                        acc != null ? acc.accountName() : (r.getProviderKeyName() == null ? "未知账号" : r.getProviderKeyName()),
                        acc != null ? acc.keyMask() : "****",
                        r.getModelId() == null ? 0L : r.getModelId(),
                        r.getModelCode() == null ? "" : r.getModelCode(),
                        w5h.toSummary(),
                        w1w.toSummary(),
                        w1m.toSummary()
                ));
            }
        }

        Map<Integer, AccountQuotaTrendAggRow> bucketMap = new HashMap<>();
        if (trendAgg != null) {
            for (AccountQuotaTrendAggRow row : trendAgg) {
                if (row.getBucketIndex() != null) {
                    bucketMap.put((int) Math.min(TREND_BUCKETS - 1, Math.max(0L, row.getBucketIndex())), row);
                }
            }
        }
        List<AccountQuotaTrendPoint> trend = new ArrayList<>(TREND_BUCKETS);
        for (int i = 0; i < TREND_BUCKETS; i++) {
            AccountQuotaTrendAggRow row = bucketMap.get(i);
            long inTok = row == null ? 0L : safeLong(row.getInputTokens());
            long cachedTok = row == null ? 0L : Math.min(inTok, safeLong(row.getCachedInputTokens()));
            long uncachedTok = inTok - cachedTok;
            long outTok = row == null ? 0L : safeLong(row.getOutputTokens());
            long reqCnt = row == null ? 0L : safeLong(row.getRequestCount());
            BigDecimal cost = row == null || row.getCostUsd() == null ? PricingCalculator.ZERO_USD : row.getCostUsd().setScale(6, RoundingMode.HALF_UP);
            String label = (i == TREND_BUCKETS - 1) ? "现在" : trendSince.plusSeconds(i * bucketSec).format(fmt);
            trend.add(new AccountQuotaTrendPoint(label, cost, uncachedTok, cachedTok, outTok, reqCnt));
        }

        return new AccountQuotaDashboardResponse(
                TimeFormats.format(now),
                settingsApi.current().grafanaQuotaEmbedUrl(),
                activeWindow,
                total5h.toSummary(),
                total1w.toSummary(),
                total1m.toSummary(),
                providerModels,
                providerKeyModels,
                trend
        );
    }

    private UsageRecordDto toUsageRecordDto(UsageRecordRow r) {
        return new UsageRecordDto(
                r.getId() == null ? 0L : r.getId(),
                r.getRequestId(),
                TimeFormats.format(r.getCreateTime()),
                TimeFormats.format(r.getFinishTime()),
                r.getUserId(),
                r.getUsername(),
                r.getApiKeyId(),
                r.getKeyPrefix(),
                r.getGroupId(),
                r.getGroupName(),
                r.getModelId(),
                r.getModelCode(),
                r.getProviderName(),
                r.getReasoningEffort(),
                r.getDisposition(),
                r.getRejectReason(),
                r.getTriggerCondition(),
                r.getHttpStatus() == null ? 200 : r.getHttpStatus(),
                r.getErrorCode(),
                safeLong(r.getQueueWaitMs()),
                safeLong(r.getExecDurationMs()),
                safeLong(r.getInputTokens()),
                safeLong(r.getCachedInputTokens()),
                safeLong(r.getOutputTokens()),
                r.getCostUsd() == null ? PricingCalculator.ZERO_USD : r.getCostUsd(),
                r.getUpstreamStopped() == null ? null : r.getUpstreamStopped() == 1,
                r.getSupportsCancel() == null ? null : r.getSupportsCancel() == 1,
                r.getRequestedModel(),
                r.getSettlementStatus(),
                r.getAttemptCount() == null ? 0 : r.getAttemptCount()
        );
    }

    private AttemptSettlementDto toAttemptDto(ConsumptionSettlementRow r) {
        return new AttemptSettlementDto(
                r.getId() == null ? 0L : r.getId(),
                r.getEventId(),
                r.getRequestId(),
                r.getAttemptId(),
                r.getSettlementKey(),
                r.getSupplierId(),
                r.getSupplierCode(),
                r.getModelId(),
                r.getModelCode(),
                r.getAccountId(),
                r.getAccountCode(),
                r.getSupplierType(),
                r.getInputPricePerMillion(),
                r.getCachedInputPricePerMillion(),
                r.getOutputPricePerMillion(),
                r.getPriceMultiplier(),
                safeLong(r.getInputTokens()),
                safeLong(r.getCachedInputTokens()),
                safeLong(r.getOutputTokens()),
                r.getZeroOutputWaived() != null && r.getZeroOutputWaived() == 1,
                r.getApiCostUsd(),
                r.getUserCostUsd(),
                r.getOverageUsd(),
                r.getFeeKnown() != null && r.getFeeKnown() == 1,
                r.getSettlementStatus(),
                r.getReconcileNote(),
                TimeFormats.format(r.getCreateTime())
        );
    }

    private static ConsumptionPeriodSummaryDto toPeriodSummary(ConsumptionDimensionAggRow row) {
        if (row == null) {
            return new ConsumptionPeriodSummaryDto(0L, 0L, 0L, 0L, PricingCalculator.ZERO_USD, PricingCalculator.ZERO_USD);
        }
        return new ConsumptionPeriodSummaryDto(
                safeLong(row.getRequestCount()),
                safeLong(row.getTotalInputTokens()),
                safeLong(row.getCachedInputTokens()),
                safeLong(row.getTotalOutputTokens()),
                row.getApiCostUsd() == null ? PricingCalculator.ZERO_USD : row.getApiCostUsd().setScale(6, RoundingMode.HALF_UP),
                row.getUserCostUsd() == null ? PricingCalculator.ZERO_USD : row.getUserCostUsd().setScale(6, RoundingMode.HALF_UP)
        );
    }

    private static String computeDeltaPercent(long cur, long prev) {
        if (prev <= 0L) return cur == 0L ? "0.0%" : "+100.0%";
        BigDecimal pct = BigDecimal.valueOf(cur - prev)
                .multiply(BigDecimal.valueOf(100L))
                .divide(BigDecimal.valueOf(prev), 1, RoundingMode.HALF_UP);
        return (pct.signum() > 0 ? "+" : "") + pct.toPlainString() + "%";
    }

    private static String computeDeltaPercent(BigDecimal cur, BigDecimal prev) {
        if (prev == null || prev.compareTo(BigDecimal.ZERO) <= 0) {
            return (cur == null || cur.compareTo(BigDecimal.ZERO) == 0) ? "0.0%" : "+100.0%";
        }
        BigDecimal pct = cur.subtract(prev)
                .multiply(BigDecimal.valueOf(100L))
                .divide(prev, 1, RoundingMode.HALF_UP);
        return (pct.signum() > 0 ? "+" : "") + pct.toPlainString() + "%";
    }

    private static long safeLong(Long v) {
        return v == null ? 0L : Math.max(0L, v);
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private static final class WindowAcc {
        BigDecimal costUsd = PricingCalculator.ZERO_USD;
        long inputTokens = 0L;
        long cachedTokens = 0L;
        long outputTokens = 0L;
        long requests = 0L;

        static WindowAcc from(BigDecimal cost, Long in, Long cached, Long out, Long req) {
            WindowAcc w = new WindowAcc();
            w.costUsd = cost == null ? PricingCalculator.ZERO_USD : cost.setScale(6, RoundingMode.HALF_UP);
            w.inputTokens = safeLong(in);
            w.cachedTokens = Math.min(w.inputTokens, safeLong(cached));
            w.outputTokens = safeLong(out);
            w.requests = safeLong(req);
            return w;
        }

        void add(WindowAcc other) {
            this.costUsd = this.costUsd.add(other.costUsd).setScale(6, RoundingMode.HALF_UP);
            this.inputTokens += other.inputTokens;
            this.cachedTokens += other.cachedTokens;
            this.outputTokens += other.outputTokens;
            this.requests += other.requests;
        }

        AccountQuotaWindowSummary toSummary() {
            long uncached = Math.max(0L, inputTokens - cachedTokens);
            long totalTok = inputTokens + outputTokens;
            String rate = inputTokens == 0L ? "0.0%"
                    : BigDecimal.valueOf(cachedTokens)
                            .multiply(BigDecimal.valueOf(100L))
                            .divide(BigDecimal.valueOf(inputTokens), 1, RoundingMode.HALF_UP)
                            .toPlainString() + "%";
            return new AccountQuotaWindowSummary(
                    costUsd, inputTokens, uncached, cachedTokens, outputTokens, totalTok, rate, requests
            );
        }
    }
}
