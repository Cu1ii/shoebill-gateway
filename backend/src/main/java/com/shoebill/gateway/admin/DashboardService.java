package com.shoebill.gateway.admin;

import com.shoebill.gateway.admin.AdminDtos.DashboardGroupSlice;
import com.shoebill.gateway.admin.AdminDtos.DashboardKpiSummary;
import com.shoebill.gateway.admin.AdminDtos.DashboardLiveResponse;
import com.shoebill.gateway.admin.AdminDtos.DashboardModelLive;
import com.shoebill.gateway.admin.AdminDtos.DashboardTrendPoint;
import com.shoebill.gateway.admin.AdminDtos.DashboardUserLiveRow;
import com.shoebill.gateway.mapper.UsageRecordMapper;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import com.shoebill.gateway.proxy.PendingRequest;
import com.shoebill.gateway.proxy.PendingRequestRegistry;
import com.shoebill.gateway.proxy.TokenSettlementMath;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.UserIdentity;
import com.shoebill.ratelimiter.CapacityMath;
import com.shoebill.ratelimiter.RateLimiterFacade;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class DashboardService {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter HHMM_FMT = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter HHMMSS_FMT = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final int TREND_BUCKETS = 12;

    record WindowSpec(String key, Duration duration, long bucketSeconds, DateTimeFormatter labelFmt) {}

    private final ConfigSnapshotStore snapshotStore;
    private final RateLimiterFacade rateLimiterFacade;
    private final PendingRequestRegistry pendingRequestRegistry;
    private final UsageRecordMapper usageRecordMapper;

    public DashboardService(
            ConfigSnapshotStore snapshotStore,
            RateLimiterFacade rateLimiterFacade,
            PendingRequestRegistry pendingRequestRegistry,
            UsageRecordMapper usageRecordMapper
    ) {
        this.snapshotStore = snapshotStore;
        this.rateLimiterFacade = rateLimiterFacade;
        this.pendingRequestRegistry = pendingRequestRegistry;
        this.usageRecordMapper = usageRecordMapper;
    }

    public DashboardLiveResponse getLiveDashboard(Long modelIdFilter, Long groupIdFilter) {
        return getLiveDashboard(modelIdFilter, groupIdFilter, "1h");
    }

    public DashboardLiveResponse getLiveDashboard(Long modelIdFilter, Long groupIdFilter, String window) {
        GatewayConfigSnapshot snap = snapshotStore.get();
        LocalDateTime now = LocalDateTime.now(SHANGHAI);
        WindowSpec spec = resolveWindow(window);
        LocalDateTime windowStart = now.minus(spec.duration());
        LocalDateTime prevStart = now.minus(spec.duration().multipliedBy(2));
        boolean dependencyDegraded = !rateLimiterFacade.pingRedis();

        List<UsageRecordRow> recent = List.of();
        try {
            recent = usageRecordMapper.selectRecentSince(prevStart, 10000);
        } catch (Exception ignored) {
            dependencyDegraded = true;
        }

        List<UsageRecordRow> currentRecords = new ArrayList<>();
        List<UsageRecordRow> previousRecords = new ArrayList<>();
        for (UsageRecordRow r : recent) {
            if (modelIdFilter != null && (r.getModelId() == null || !r.getModelId().equals(modelIdFilter))) {
                continue;
            }
            if (groupIdFilter != null && (r.getGroupId() == null || !r.getGroupId().equals(groupIdFilter))) {
                continue;
            }
            if (r.getCreateTime() == null || !r.getCreateTime().isBefore(windowStart)) {
                currentRecords.add(r);
            } else if (!r.getCreateTime().isBefore(prevStart)) {
                previousRecords.add(r);
            }
        }

        DashboardKpiSummary kpis = computeKpis(currentRecords, previousRecords.size(), spec);
        List<DashboardTrendPoint> trend = computeTrend(currentRecords, now, spec);
        List<DashboardModelLive> models = computeModels(snap, modelIdFilter, groupIdFilter);
        List<DashboardUserLiveRow> users = computeUsers(snap, modelIdFilter, groupIdFilter);

        return new DashboardLiveResponse(
                now.format(TS_FMT),
                1L,
                dependencyDegraded,
                snap.grafanaEmbedUrl(),
                kpis,
                trend,
                models,
                users
        );
    }

    static WindowSpec resolveWindow(String window) {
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

    static String computeDeltaPercent(long currentTotal, long previousTotal) {
        if (previousTotal == 0L) {
            return currentTotal == 0L ? "+0.0%" : "+100.0%";
        }
        BigDecimal delta = BigDecimal.valueOf(currentTotal - previousTotal)
                .multiply(BigDecimal.valueOf(100L))
                .divide(BigDecimal.valueOf(previousTotal), 1, RoundingMode.HALF_UP);
        return (delta.compareTo(BigDecimal.ZERO) >= 0 ? "+" : "") + delta.toPlainString() + "%";
    }

    DashboardKpiSummary computeKpis(List<UsageRecordRow> records, long previousTotal, WindowSpec spec) {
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
        BigDecimal totalCostUsd = BigDecimal.ZERO;

        List<Long> execDurations = new ArrayList<>();
        for (UsageRecordRow r : records) {
            String disp = r.getDisposition();
            String rr = r.getRejectReason();
            String tc = r.getTriggerCondition();

            boolean isExcluded = "caller_cancelled".equals(disp)
                    || "invalid_api_key".equals(rr)
                    || "model_not_found".equals(rr)
                    || "model_forbidden".equals(rr)
                    || "insufficient_quota".equals(rr);
            if (isExcluded) {
                excluded++;
            }
            if (("direct_allow".equals(disp) || "queued_allow".equals(disp))
                    && r.getIsSuccess() != null && r.getIsSuccess() == 1) {
                upstreamOk++;
            }
            if (tc != null && !tc.isBlank()) {
                rateLimited++;
            }
            if ("queued_allow".equals(disp)) {
                queuedAllowed++;
            }
            if ("queue_timeout".equals(rr)) {
                queueTimeout++;
            }
            if ("service_rate_limit".equals(rr)) {
                serviceQps++;
            }
            if ("single_request_over_tpm".equals(rr)) {
                overTpm++;
            }
            if ("upstream_429".equals(rr)) {
                upstream429++;
            }
            if ("insufficient_quota".equals(rr)) {
                insufficientQuota++;
            }
            if ("exec_timeout".equals(disp)) {
                execTimeout++;
            }
            long inTok = r.getInputTokens() == null ? 0L : Math.max(0L, r.getInputTokens());
            long cachedTok = r.getCachedInputTokens() == null ? 0L : Math.max(0L, r.getCachedInputTokens());
            totalPromptTokens += inTok;
            totalCachedPromptTokens += Math.min(cachedTok, inTok);
            if (r.getCostUsd() != null && r.getCostUsd().compareTo(BigDecimal.ZERO) > 0) {
                totalCostUsd = totalCostUsd.add(r.getCostUsd());
            }
            if (r.getExecDurationMs() != null && r.getExecDurationMs() > 0L
                    && ("direct_allow".equals(disp) || "queued_allow".equals(disp) || "exec_timeout".equals(disp))) {
                execDurations.add(r.getExecDurationMs());
            }
        }

        long denom = Math.max(0L, total - excluded);
        String successRate = denom == 0L
                ? "100.00%"
                : BigDecimal.valueOf(upstreamOk * 100L)
                        .divide(BigDecimal.valueOf(denom), 2, RoundingMode.HALF_UP)
                        .toPlainString() + "%";
        String rps = BigDecimal.valueOf(total)
                .divide(BigDecimal.valueOf(spec.duration().toSeconds()), 1, RoundingMode.HALF_UP)
                .toPlainString();
        String deltaPercent = computeDeltaPercent(total, previousTotal);

        execDurations.sort(Long::compareTo);
        String avgSec = formatSeconds(average(execDurations));
        String p95Sec = formatSeconds(percentile(execDurations, 0.95));
        String p99Sec = formatSeconds(percentile(execDurations, 0.99));
        String cacheHitRate = totalPromptTokens == 0L
                ? "0.0%"
                : BigDecimal.valueOf(totalCachedPromptTokens)
                        .multiply(BigDecimal.valueOf(100L))
                        .divide(BigDecimal.valueOf(totalPromptTokens), 1, RoundingMode.HALF_UP)
                        .toPlainString() + "%";

        return new DashboardKpiSummary(
                total,
                rps,
                deltaPercent,
                successRate,
                rateLimited,
                queuedAllowed,
                queueTimeout,
                serviceQps,
                overTpm,
                upstream429,
                insufficientQuota,
                p99Sec,
                avgSec,
                p95Sec,
                execTimeout,
                totalPromptTokens,
                totalCachedPromptTokens,
                cacheHitRate,
                TokenSettlementMath.normalizeDisplayDecimal(totalCostUsd.setScale(6, RoundingMode.HALF_UP))
        );
    }

    List<DashboardTrendPoint> computeTrend(List<UsageRecordRow> records, LocalDateTime now, WindowSpec spec) {
        int buckets = TREND_BUCKETS;
        long[] direct = new long[buckets];
        long[] queued = new long[buckets];
        long[] up429 = new long[buckets];
        long[] gw429 = new long[buckets];
        long[] q403 = new long[buckets];

        LocalDateTime windowStart = now.minus(spec.duration());
        long bucketSeconds = spec.bucketSeconds();
        for (UsageRecordRow r : records) {
            if (r.getCreateTime() == null || r.getCreateTime().isBefore(windowStart)) {
                continue;
            }
            long secs = Duration.between(windowStart, r.getCreateTime()).toSeconds();
            int idx = (int) Math.min(buckets - 1, Math.max(0, secs / bucketSeconds));
            String disp = r.getDisposition();
            String rr = r.getRejectReason();
            if ("direct_allow".equals(disp)) {
                direct[idx]++;
            } else if ("queued_allow".equals(disp)) {
                queued[idx]++;
            } else if ("upstream_429".equals(rr)) {
                up429[idx]++;
            } else if ("insufficient_quota".equals(rr)) {
                q403[idx]++;
            } else if ("service_rate_limit".equals(rr)
                    || "single_request_over_tpm".equals(rr)
                    || "queue_full".equals(rr)
                    || "queue_timeout".equals(rr)) {
                gw429[idx]++;
            }
        }

        List<DashboardTrendPoint> list = new ArrayList<>(buckets);
        for (int i = 0; i < buckets; i++) {
            String label = (i == buckets - 1)
                    ? "现在"
                    : windowStart.plusSeconds(i * bucketSeconds).format(spec.labelFmt());
            list.add(new DashboardTrendPoint(label, direct[i], queued[i], up429[i], gw429[i], q403[i]));
        }
        return list;
    }

    private List<DashboardModelLive> computeModels(
            GatewayConfigSnapshot snap,
            Long modelIdFilter,
            Long groupIdFilter
    ) {
        Map<String, Long> queuedByGm = pendingRequestRegistry.queuedCountByGroupModel();
        Map<Long, List<GroupModelPolicy>> byModel = new HashMap<>();
        for (GroupModelPolicy gm : snap.allGroupModels()) {
            if (groupIdFilter != null && gm.groupId() != groupIdFilter) {
                continue;
            }
            byModel.computeIfAbsent(gm.modelId(), id -> new ArrayList<>()).add(gm);
        }

        List<DashboardModelLive> result = new ArrayList<>();
        List<ModelPolicy> sortedModels = snap.byModelId().values().stream()
                .filter(m -> modelIdFilter == null || m.modelId() == modelIdFilter)
                .sorted(Comparator.comparingLong(ModelPolicy::modelId))
                .toList();

        for (ModelPolicy m : sortedModels) {
            BigDecimal factor = BigDecimal.ONE;
            try {
                factor = rateLimiterFacade.readCurrentDownscaleFactor(m.modelId());
            } catch (Exception ignored) {
            }
            long availableModel = CapacityMath.effectiveModelConcurrency(m.totalConcurrency(), factor);
            List<GroupModelPolicy> slices = byModel.getOrDefault(m.modelId(), List.of());

            long modelActive = 0L;
            long modelQueued = 0L;
            List<DashboardGroupSlice> groupSlices = new ArrayList<>(slices.size());
            for (GroupModelPolicy gm : slices) {
                long ga = 0L;
                try {
                    ga = rateLimiterFacade.readGroupActiveConcurrency(gm.groupId(), m.modelId());
                } catch (Exception ignored) {
                }
                long gAvail = CapacityMath.effectiveGroupConcurrency(m.totalConcurrency(), factor, gm.capacityPercent());
                long gQueue = queuedByGm.getOrDefault(gm.groupId() + ":" + m.modelId(), 0L);
                modelActive += ga;
                modelQueued += gQueue;
                groupSlices.add(new DashboardGroupSlice(
                        gm.groupId(),
                        gm.groupName(),
                        ga,
                        gm.groupConfiguredConc(),
                        gAvail,
                        gQueue
                ));
            }
            String factorStr = factor.setScale(2, RoundingMode.HALF_UP).toPlainString();
            String hint = factor.compareTo(BigDecimal.ONE) < 0
                    ? "已触发上游 429 降容（静默 60s 后每分钟恢复 10%）"
                    : "容量正常";
            result.add(new DashboardModelLive(
                    m.modelId(),
                    m.modelCode(),
                    m.totalConcurrency(),
                    availableModel,
                    modelActive,
                    factorStr,
                    hint,
                    modelQueued,
                    groupSlices
            ));
        }
        return result;
    }

    private List<DashboardUserLiveRow> computeUsers(
            GatewayConfigSnapshot snap,
            Long modelIdFilter,
            Long groupIdFilter
    ) {
        Map<String, DashboardUserLiveRow> rows = new LinkedHashMap<>();
        for (PendingRequest pr : pendingRequestRegistry.snapshotAllActive()) {
            long uid = pr.lease().userId();
            long gid = pr.lease().groupId();
            long mid = pr.lease().modelId();
            if (modelIdFilter != null && mid != modelIdFilter) {
                continue;
            }
            if (groupIdFilter != null && gid != groupIdFilter) {
                continue;
            }
            String key = uid + ":" + gid + ":" + mid;
            if (rows.containsKey(key)) {
                continue;
            }
            UserIdentity user = snap.byUserId().get(uid);
            ModelPolicy model = snap.byModelId().get(mid);
            GroupModelPolicy gm = snap.findGroupModel(gid, mid);
            if (user == null || model == null || gm == null) {
                continue;
            }
            long activeConc = 0L;
            long queuedCnt = 0L;
            String holder = null;
            try {
                activeConc = rateLimiterFacade.readUserActiveConcurrency(uid, gid, mid);
                queuedCnt = rateLimiterFacade.readUserQueuedCount(uid);
                holder = rateLimiterFacade.readStarvationHolder(gid, mid);
            } catch (Exception ignored) {
            }
            boolean starvation = pr.requestId().equals(holder);
            String triggerState = starvation
                    ? "starvation_reserved"
                    : (queuedCnt > 0L
                            ? (activeConc >= gm.userConcurrencyLimit() ? "user_concurrency_limit" : "group_concurrency_full")
                            : "direct");
            rows.put(key, new DashboardUserLiveRow(
                    uid,
                    user.username(),
                    gid,
                    gm.groupName(),
                    mid,
                    model.modelCode(),
                    activeConc,
                    gm.userConcurrencyLimit(),
                    queuedCnt,
                    gm.userQueueLimit(),
                    triggerState,
                    starvation
            ));
        }
        return new ArrayList<>(rows.values());
    }

    private static long average(List<Long> sorted) {
        if (sorted.isEmpty()) {
            return 0L;
        }
        long sum = 0L;
        for (long v : sorted) {
            sum += v;
        }
        return sum / sorted.size();
    }

    private static long percentile(List<Long> sorted, double p) {
        if (sorted.isEmpty()) {
            return 0L;
        }
        int idx = Math.min(sorted.size() - 1, Math.max(0, (int) Math.ceil(p * sorted.size()) - 1));
        return sorted.get(idx);
    }

    private static String formatSeconds(long ms) {
        if (ms <= 0L) {
            return "0.00s";
        }
        return BigDecimal.valueOf(ms)
                .divide(BigDecimal.valueOf(1000L), 2, RoundingMode.HALF_UP)
                .toPlainString() + "s";
    }
}
