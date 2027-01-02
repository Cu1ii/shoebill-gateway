package com.shoebill.reporter.internal.service;

import com.shoebill.common.util.TimeFormats;
import com.shoebill.consumption.api.ConsumptionQueryApi;
import com.shoebill.consumption.api.ConsumptionQueryApi.RecordSummaryRow;
import com.shoebill.ratelimiter.api.CapacityMath;
import com.shoebill.ratelimiter.api.RateLimiterFacade;
import com.shoebill.reporter.dto.ActiveSlotSnapshot;
import com.shoebill.reporter.api.ShoebillReporter;
import com.shoebill.reporter.internal.admin.ReporterDtos.DashboardGroupSlice;
import com.shoebill.reporter.internal.admin.ReporterDtos.DashboardKpiSummary;
import com.shoebill.reporter.internal.admin.ReporterDtos.DashboardLiveResponse;
import com.shoebill.reporter.internal.admin.ReporterDtos.DashboardModelLive;
import com.shoebill.reporter.internal.admin.ReporterDtos.DashboardTrendPoint;
import com.shoebill.reporter.internal.admin.ReporterDtos.DashboardUserLiveRow;
import com.shoebill.resourcegroup.dto.GroupModelPolicyView;
import com.shoebill.resourcegroup.api.ResourceGroupApi;
import com.shoebill.settings.api.SettingsApi;
import com.shoebill.supplier.api.SupplierCatalogApi;
import com.shoebill.supplier.dto.SupplierModelView;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

/**
 * 实况看板聚合服务，融合消费记录、实时容量/降容因子、活跃槽位与限流状态生成 KPI、趋势、模型及用户视图。
 * 在限流或查询依赖异常时进行降级标记并尽量返回可用数据。
 */
@Service
public class ReporterLiveDashboardService {

    private static final DateTimeFormatter HHMM_FMT = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter HHMMSS_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final int TREND_BUCKETS = 12;

    private final ConsumptionQueryApi consumptionQueryApi;
    private final SupplierCatalogApi supplierCatalogApi;
    private final ResourceGroupApi resourceGroupApi;
    private final SettingsApi settingsApi;
    private final ShoebillReporter reporter;
    private final ObjectProvider<RateLimiterFacade> rateLimiterProvider;

    public ReporterLiveDashboardService(
            ConsumptionQueryApi consumptionQueryApi,
            SupplierCatalogApi supplierCatalogApi,
            ResourceGroupApi resourceGroupApi,
            SettingsApi settingsApi,
            ShoebillReporter reporter,
            ObjectProvider<RateLimiterFacade> rateLimiterProvider
    ) {
        this.consumptionQueryApi = consumptionQueryApi;
        this.supplierCatalogApi = supplierCatalogApi;
        this.resourceGroupApi = resourceGroupApi;
        this.settingsApi = settingsApi;
        this.reporter = reporter;
        this.rateLimiterProvider = rateLimiterProvider;
    }

    /**
     * 聚合指定窗口的 KPI、趋势、模型容量与用户实时状态，并与前一等长窗口对比。
     */
    public DashboardLiveResponse getLiveDashboard(Long modelIdFilter, Long groupIdFilter, String window) {
        LocalDateTime now = TimeFormats.now();
        WindowSpec spec = resolveWindow(window);
        LocalDateTime windowStart = now.minus(spec.duration());
        LocalDateTime prevStart = now.minus(spec.duration().multipliedBy(2));

        RateLimiterFacade rateLimiterFacade = rateLimiterProvider.getIfAvailable();
        boolean dependencyDegraded = rateLimiterFacade != null && !rateLimiterFacade.pingRedis();

        List<RecordSummaryRow> recent = List.of();
        try {
            recent = consumptionQueryApi.queryRecentRecordsForWindow(
                    TimeFormats.format(prevStart),
                    TimeFormats.format(now),
                    modelIdFilter,
                    groupIdFilter,
                    10_000
            );
        } catch (Exception ignored) {
            dependencyDegraded = true;
        }

        List<RecordSummaryRow> currentRecords = new ArrayList<>();
        List<RecordSummaryRow> previousRecords = new ArrayList<>();
        for (RecordSummaryRow r : recent) {
            LocalDateTime ct = TimeFormats.parse(r.createTime());
            if (ct == null || !ct.isBefore(windowStart)) {
                currentRecords.add(r);
            } else if (!ct.isBefore(prevStart)) {
                previousRecords.add(r);
            }
        }

        DashboardKpiSummary kpis = computeKpis(currentRecords, previousRecords.size(), spec);
        List<DashboardTrendPoint> trend = computeTrend(currentRecords, now, spec);
        List<DashboardModelLive> models = computeModels(rateLimiterFacade, modelIdFilter, groupIdFilter);
        List<DashboardUserLiveRow> users = computeUsers(rateLimiterFacade, modelIdFilter, groupIdFilter);

        return new DashboardLiveResponse(
                TimeFormats.format(now),
                1L,
                dependencyDegraded,
                settingsApi.current().grafanaEmbedUrl(),
                kpis,
                trend,
                models,
                users
        );
    }

    private DashboardKpiSummary computeKpis(List<RecordSummaryRow> records, long previousTotal, WindowSpec spec) {
        long total = records.size();
        long excluded = 0L;
        long upstreamOk = 0L;
        long rateLimited = 0L;
        long queuedAllowed = 0L;
        long queueTimeout = 0L;
        long serviceQps = 0L;
        long overTpm = 0L;
        long upstream429 = 0L;
        long insufficientQuota = 0L;
        long execTimeout = 0L;
        long totalPromptTokens = 0L;
        long totalCachedPromptTokens = 0L;
        BigDecimal totalCostUsd = BigDecimal.ZERO.setScale(6);
        List<Long> execDurations = new ArrayList<>();

        for (RecordSummaryRow r : records) {
            String disp = r.disposition();
            String rr = r.rejectReason();
            boolean isExcluded = "caller_cancelled".equals(disp)
                    || "invalid_api_key".equals(rr)
                    || "model_not_found".equals(rr)
                    || "model_forbidden".equals(rr)
                    || "insufficient_quota".equals(rr);
            if (isExcluded) excluded++;
            if (("direct_allow".equals(disp) || "queued_allow".equals(disp)) && r.success()) upstreamOk++;
            if ("queued_allow".equals(disp)) {
                queuedAllowed++;
                rateLimited++;
            }
            if ("queue_timeout".equals(rr)) { queueTimeout++; rateLimited++; }
            if ("service_rate_limit".equals(rr)) { serviceQps++; rateLimited++; }
            if ("single_request_over_tpm".equals(rr)) { overTpm++; rateLimited++; }
            if ("queue_full".equals(rr)) { rateLimited++; }
            if ("upstream_429".equals(rr)) { upstream429++; rateLimited++; }
            if ("insufficient_quota".equals(rr)) insufficientQuota++;
            if ("exec_timeout".equals(disp)) execTimeout++;

            long inTok = Math.max(0L, r.inputTokens());
            long cachedTok = Math.min(inTok, Math.max(0L, r.cachedInputTokens()));
            totalPromptTokens += inTok;
            totalCachedPromptTokens += cachedTok;
            if (r.costUsd() != null && r.costUsd().compareTo(BigDecimal.ZERO) > 0) {
                totalCostUsd = totalCostUsd.add(r.costUsd());
            }
            if (r.execDurationMs() > 0L && ("direct_allow".equals(disp) || "queued_allow".equals(disp) || "exec_timeout".equals(disp))) {
                execDurations.add(r.execDurationMs());
            }
        }

        long denom = Math.max(0L, total - excluded);
        String successRate = denom == 0L ? "100.00%"
                : BigDecimal.valueOf(upstreamOk * 100L).divide(BigDecimal.valueOf(denom), 2, RoundingMode.HALF_UP).toPlainString() + "%";
        String rps = BigDecimal.valueOf(total)
                .divide(BigDecimal.valueOf(spec.duration().toSeconds()), 1, RoundingMode.HALF_UP)
                .toPlainString();
        String deltaPercent = computeDeltaPercent(total, previousTotal);
        execDurations.sort(Long::compareTo);
        String cacheHitRate = totalPromptTokens == 0L ? "0.0%"
                : BigDecimal.valueOf(totalCachedPromptTokens * 100L).divide(BigDecimal.valueOf(totalPromptTokens), 1, RoundingMode.HALF_UP).toPlainString() + "%";

        return new DashboardKpiSummary(
                total, rps, deltaPercent, successRate, rateLimited, queuedAllowed, queueTimeout,
                serviceQps, overTpm, upstream429, insufficientQuota,
                formatSeconds(percentile(execDurations, 0.99)),
                formatSeconds(average(execDurations)),
                formatSeconds(percentile(execDurations, 0.95)),
                execTimeout, totalPromptTokens, totalCachedPromptTokens, cacheHitRate,
                totalCostUsd.setScale(6, RoundingMode.HALF_UP)
        );
    }

    private List<DashboardTrendPoint> computeTrend(List<RecordSummaryRow> records, LocalDateTime now, WindowSpec spec) {
        long[] direct = new long[TREND_BUCKETS];
        long[] queued = new long[TREND_BUCKETS];
        long[] up429 = new long[TREND_BUCKETS];
        long[] gw429 = new long[TREND_BUCKETS];
        long[] q403 = new long[TREND_BUCKETS];

        LocalDateTime windowStart = now.minus(spec.duration());
        long bucketSec = spec.bucketSeconds();
        for (RecordSummaryRow r : records) {
            LocalDateTime ct = TimeFormats.parse(r.createTime());
            if (ct == null || ct.isBefore(windowStart)) continue;
            int idx = (int) Math.min(TREND_BUCKETS - 1, Math.max(0L, Duration.between(windowStart, ct).toSeconds() / bucketSec));
            if ("direct_allow".equals(r.disposition())) direct[idx]++;
            else if ("queued_allow".equals(r.disposition())) queued[idx]++;
            else if ("upstream_429".equals(r.rejectReason())) up429[idx]++;
            else if ("insufficient_quota".equals(r.rejectReason())) q403[idx]++;
            else if ("service_rate_limit".equals(r.rejectReason())
                    || "single_request_over_tpm".equals(r.rejectReason())
                    || "queue_full".equals(r.rejectReason())
                    || "queue_timeout".equals(r.rejectReason())) gw429[idx]++;
        }

        List<DashboardTrendPoint> list = new ArrayList<>(TREND_BUCKETS);
        for (int i = 0; i < TREND_BUCKETS; i++) {
            String label = (i == TREND_BUCKETS - 1) ? "现在" : windowStart.plusSeconds(i * bucketSec).format(spec.labelFmt());
            list.add(new DashboardTrendPoint(label, direct[i], queued[i], up429[i], gw429[i], q403[i]));
        }
        return list;
    }

    private List<DashboardModelLive> computeModels(
            RateLimiterFacade rateLimiterFacade,
            Long modelIdFilter,
            Long groupIdFilter
    ) {
        Map<String, Long> queuedByGm = reporter.queuedCountByGroupModel();
        Map<Long, List<GroupModelPolicyView>> byModel = new HashMap<>();
        for (GroupModelPolicyView gm : resourceGroupApi.listAllGroupModels()) {
            if (groupIdFilter != null && gm.groupId() != groupIdFilter) continue;
            byModel.computeIfAbsent(gm.modelId(), id -> new ArrayList<>()).add(gm);
        }

        List<SupplierModelView> models = supplierCatalogApi.listAllModels().stream()
                .filter(m -> modelIdFilter == null || m.id() == modelIdFilter)
                .sorted(Comparator.comparingLong(SupplierModelView::id))
                .toList();

        List<DashboardModelLive> result = new ArrayList<>(models.size());
        for (SupplierModelView m : models) {
            BigDecimal factor = BigDecimal.ONE;
            if (rateLimiterFacade != null) {
                try { factor = rateLimiterFacade.readCurrentDownscaleFactor(m.id()); } catch (Exception ignored) {}
            }
            long availModel = CapacityMath.effectiveModelConcurrency(m.totalConcurrency(), factor);
            List<GroupModelPolicyView> slices = byModel.getOrDefault(m.id(), List.of());
            long modelActive = 0L;
            long modelQueued = 0L;
            List<DashboardGroupSlice> groupSlices = new ArrayList<>(slices.size());
            for (GroupModelPolicyView gm : slices) {
                long ga = 0L;
                if (rateLimiterFacade != null) {
                    try { ga = rateLimiterFacade.readGroupActiveConcurrency(gm.groupId(), m.id()); } catch (Exception ignored) {}
                }
                long gAvail = CapacityMath.effectiveGroupConcurrency(m.totalConcurrency(), factor, gm.capacityPercent());
                long gQueue = queuedByGm.getOrDefault(gm.groupId() + ":" + m.id(), 0L);
                modelActive += ga;
                modelQueued += gQueue;
                groupSlices.add(new DashboardGroupSlice(gm.groupId(), gm.groupName(), ga, gm.groupConcurrency(), gAvail, gQueue));
            }
            String factorStr = factor.setScale(2, RoundingMode.HALF_UP).toPlainString();
            String hint = factor.compareTo(BigDecimal.ONE) < 0
                    ? "已触发上游 429 降容（静默 60s 后每分钟恢复 10%）" : "容量正常";
            result.add(new DashboardModelLive(
                    m.id(), m.modelCode(), m.totalConcurrency(), availModel, modelActive,
                    factorStr, hint, modelQueued, groupSlices));
        }
        return result;
    }

    private List<DashboardUserLiveRow> computeUsers(
            RateLimiterFacade rateLimiterFacade,
            Long modelIdFilter,
            Long groupIdFilter
    ) {
        Map<String, DashboardUserLiveRow> rows = new LinkedHashMap<>();
        for (ActiveSlotSnapshot slot : reporter.listActiveSlots()) {
            if (modelIdFilter != null && slot.modelId() != modelIdFilter) continue;
            if (groupIdFilter != null && slot.groupId() != groupIdFilter) continue;
            String key = slot.userId() + ":" + slot.groupId() + ":" + slot.modelId();
            if (rows.containsKey(key)) continue;

            GroupModelPolicyView gm = resourceGroupApi.getGroupModelPolicy(slot.groupId(), slot.modelId()).orElse(null);
            long uConcLim = gm == null ? 50L : gm.userConcurrencyLimit();
            long uQueueLim = gm == null ? 100L : gm.userQueueLimit();
            long activeConc = 0L;
            long queuedCnt = 0L;
            String holder = null;
            if (rateLimiterFacade != null) {
                try {
                    activeConc = rateLimiterFacade.readUserActiveConcurrency(slot.userId(), slot.groupId(), slot.modelId());
                    queuedCnt = rateLimiterFacade.readUserQueuedCount(slot.userId());
                    holder = rateLimiterFacade.readStarvationHolder(slot.groupId(), slot.modelId());
                } catch (Exception ignored) {}
            }
            boolean starvation = slot.requestId().equals(holder);
            String state = starvation ? "starvation_reserved"
                    : (queuedCnt > 0L ? (activeConc >= uConcLim ? "user_concurrency_limit" : "group_concurrency_full") : "direct");
            rows.put(key, new DashboardUserLiveRow(
                    slot.userId(), slot.username(), slot.groupId(), slot.groupName(),
                    slot.modelId(), slot.modelCode(), activeConc, uConcLim, queuedCnt, uQueueLim, state, starvation));
        }
        return new ArrayList<>(rows.values());
    }

    private static WindowSpec resolveWindow(String window) {
        if (window == null || window.isBlank()) {
            return new WindowSpec("1h", Duration.ofHours(1), 300L, HHMM_FMT);
        }
        return switch (window.trim()) {
            case "5m" -> new WindowSpec("5m", Duration.ofMinutes(5), 25L, HHMMSS_FMT);
            case "6h" -> new WindowSpec("6h", Duration.ofHours(6), 1800L, HHMM_FMT);
            case "24h" -> new WindowSpec("24h", Duration.ofHours(24), 7200L, HHMM_FMT);
            default -> new WindowSpec("1h", Duration.ofHours(1), 300L, HHMM_FMT);
        };
    }

    private static String computeDeltaPercent(long currentTotal, long previousTotal) {
        if (previousTotal == 0L) return currentTotal == 0L ? "+0.0%" : "+100.0%";
        BigDecimal delta = BigDecimal.valueOf(currentTotal - previousTotal)
                .multiply(BigDecimal.valueOf(100L))
                .divide(BigDecimal.valueOf(previousTotal), 1, RoundingMode.HALF_UP);
        return (delta.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "") + delta.toPlainString() + "%";
    }

    private static long average(List<Long> sorted) {
        if (sorted.isEmpty()) return 0L;
        long sum = 0L;
        for (long v : sorted) sum += v;
        return sum / sorted.size();
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) return 0L;
        return sorted.get(Math.min(sorted.size() - 1, Math.max(0, (int) Math.ceil(p * sorted.size()) - 1)));
    }

    private static String formatSeconds(long ms) {
        if (ms <= 0L) return "0.00s";
        return BigDecimal.valueOf(ms).divide(BigDecimal.valueOf(1000L), 2, RoundingMode.HALF_UP).toPlainString() + "s";
    }

    private record WindowSpec(String key, Duration duration, long bucketSeconds, DateTimeFormatter labelFmt) {}
}
