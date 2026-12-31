package com.shoebill.gateway.admin;

import com.shoebill.gateway.admin.AdminDtos.AccountQuotaDashboardResponse;
import com.shoebill.gateway.admin.AdminDtos.AccountQuotaTrendPoint;
import com.shoebill.gateway.admin.AdminDtos.AccountQuotaWindowSummary;
import com.shoebill.gateway.admin.AdminDtos.DashboardGroupSlice;
import com.shoebill.gateway.admin.AdminDtos.DashboardKpiSummary;
import com.shoebill.gateway.admin.AdminDtos.DashboardLiveResponse;
import com.shoebill.gateway.admin.AdminDtos.DashboardModelLive;
import com.shoebill.gateway.admin.AdminDtos.DashboardTrendPoint;
import com.shoebill.gateway.admin.AdminDtos.DashboardUserLiveRow;
import com.shoebill.gateway.admin.AdminDtos.ProviderKeyModelQuotaRow;
import com.shoebill.gateway.admin.AdminDtos.ProviderModelQuotaRow;
import com.shoebill.gateway.mapper.UsageRecordMapper;
import com.shoebill.gateway.mapper.entity.AccountQuotaTrendAggRow;
import com.shoebill.gateway.mapper.entity.ProviderModelWindowAggRow;
import com.shoebill.gateway.mapper.entity.UsageRecordRow;
import com.shoebill.gateway.proxy.PendingRequest;
import com.shoebill.gateway.proxy.PendingRequestRegistry;
import com.shoebill.gateway.proxy.TokenSettlementMath;
import com.shoebill.gateway.snapshot.ConfigSnapshotStore;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.GroupModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ModelPolicy;
import com.shoebill.gateway.snapshot.GatewayConfigSnapshot.ProviderKeyMeta;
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
    private static final DateTimeFormatter MMDD_HHMM_FMT = DateTimeFormatter.ofPattern("MM-dd HH:mm");
    private static final DateTimeFormatter MMDD_FMT = DateTimeFormatter.ofPattern("MM-dd");
    private static final int TREND_BUCKETS = 12;

    record WindowSpec(String key, Duration duration, long bucketSeconds, DateTimeFormatter labelFmt) {}

    record QuotaTrendSpec(String key, Duration duration, int buckets, long bucketSeconds, DateTimeFormatter labelFmt) {}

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

    public AccountQuotaDashboardResponse getAccountQuotaDashboard(
            Long providerIdFilter,
            Long providerKeyIdFilter,
            Long modelIdFilter,
            String window
    ) {
        GatewayConfigSnapshot snap = snapshotStore.get();
        LocalDateTime now = LocalDateTime.now(SHANGHAI);
        LocalDateTime since5h = now.minusHours(5);
        LocalDateTime since7d = now.minusDays(7);
        LocalDateTime since30d = now.minusDays(30);
        QuotaTrendSpec trendSpec = resolveQuotaTrendSpec(window);
        LocalDateTime trendSince = now.minus(trendSpec.duration());

        List<ProviderModelWindowAggRow> aggRows = usageRecordMapper.selectProviderModelWindowStats(
                since30d, since7d, since5h, providerIdFilter, providerKeyIdFilter, modelIdFilter);
        if (aggRows == null) {
            aggRows = List.of();
        }
        List<AccountQuotaTrendAggRow> trendRows = usageRecordMapper.selectAccountQuotaTrend(
                trendSince, trendSpec.bucketSeconds(), providerIdFilter, providerKeyIdFilter, modelIdFilter);
        if (trendRows == null) {
            trendRows = List.of();
        }

        WindowAcc total5h = new WindowAcc();
        WindowAcc total1w = new WindowAcc();
        WindowAcc total1m = new WindowAcc();

        Map<Long, String> providerNameFallback = new HashMap<>();
        for (ModelPolicy mp : snap.byModelId().values()) {
            providerNameFallback.putIfAbsent(mp.providerId(), mp.providerName());
        }

        Map<String, ProviderModelAcc> pmAccMap = new LinkedHashMap<>();
        List<ProviderKeyModelQuotaRow> providerKeyModels = new ArrayList<>(aggRows.size());

        for (ProviderModelWindowAggRow r : aggRows) {
            if (r.getProviderId() == null || r.getModelId() == null) {
                continue;
            }
            long pid = r.getProviderId();
            long mid = r.getModelId();
            ModelPolicy mp = snap.byModelId().get(mid);
            String providerName = mp != null
                    ? mp.providerName()
                    : providerNameFallback.getOrDefault(pid, "供应商#" + pid);
            String modelCode = (r.getModelCode() != null && !r.getModelCode().isBlank())
                    ? r.getModelCode()
                    : (mp != null ? mp.modelCode() : "model#" + mid);

            WindowAcc row5h = WindowAcc.from(r.getCostUsd5h(), r.getInputTokens5h(), r.getCachedInputTokens5h(), r.getOutputTokens5h(), r.getRequests5h());
            WindowAcc row1w = WindowAcc.from(r.getCostUsd1w(), r.getInputTokens1w(), r.getCachedInputTokens1w(), r.getOutputTokens1w(), r.getRequests1w());
            WindowAcc row1m = WindowAcc.from(r.getCostUsd1m(), r.getInputTokens1m(), r.getCachedInputTokens1m(), r.getOutputTokens1m(), r.getRequests1m());

            total5h.add(row5h);
            total1w.add(row1w);
            total1m.add(row1m);

            String pmKey = pid + ":" + mid;
            ProviderModelAcc pmAcc = pmAccMap.computeIfAbsent(pmKey, k -> new ProviderModelAcc(
                    pid,
                    providerName,
                    mid,
                    mp != null ? mp.modelCode() : modelCode,
                    mp != null ? mp.upstreamModel() : modelCode,
                    mp != null ? TokenSettlementMath.normalizeDisplayDecimal(mp.inputPricePerMillion()) : TokenSettlementMath.ZERO_USD,
                    mp != null ? TokenSettlementMath.normalizeDisplayDecimal(mp.cachedInputPricePerMillion()) : TokenSettlementMath.ZERO_USD,
                    mp != null ? TokenSettlementMath.normalizeDisplayDecimal(mp.outputPricePerMillion()) : TokenSettlementMath.ZERO_USD
            ));
            pmAcc.w5h.add(row5h);
            pmAcc.w1w.add(row1w);
            pmAcc.w1m.add(row1m);

            Long pkId = r.getProviderKeyId();
            ProviderKeyMeta keyMeta = pkId == null ? null : snap.byProviderKeyId().get(pkId);
            String keyName;
            String keyMask;
            if (pkId == null) {
                keyName = "历史记录（未关联 Key）";
                keyMask = "—";
            } else if (keyMeta != null) {
                keyName = keyMeta.name();
                keyMask = keyMeta.keyMask();
            } else {
                keyName = (r.getProviderKeyName() != null && !r.getProviderKeyName().isBlank())
                        ? r.getProviderKeyName()
                        : "Key#" + pkId;
                keyMask = "已删除";
            }

            providerKeyModels.add(new ProviderKeyModelQuotaRow(
                    pid,
                    providerName,
                    pkId,
                    keyName,
                    keyMask,
                    mid,
                    mp != null ? mp.modelCode() : modelCode,
                    row5h.toSummary(),
                    row1w.toSummary(),
                    row1m.toSummary()
            ));
        }

        if (providerKeyIdFilter == null) {
            for (ModelPolicy mp : snap.byModelId().values()) {
                if (providerIdFilter != null && mp.providerId() != providerIdFilter) {
                    continue;
                }
                if (modelIdFilter != null && mp.modelId() != modelIdFilter) {
                    continue;
                }
                String pmKey = mp.providerId() + ":" + mp.modelId();
                pmAccMap.computeIfAbsent(pmKey, k -> new ProviderModelAcc(
                        mp.providerId(),
                        mp.providerName(),
                        mp.modelId(),
                        mp.modelCode(),
                        mp.upstreamModel(),
                        TokenSettlementMath.normalizeDisplayDecimal(mp.inputPricePerMillion()),
                        TokenSettlementMath.normalizeDisplayDecimal(mp.cachedInputPricePerMillion()),
                        TokenSettlementMath.normalizeDisplayDecimal(mp.outputPricePerMillion())
                ));
            }
        }

        List<ProviderModelQuotaRow> providerModels = pmAccMap.values().stream()
                .map(ProviderModelAcc::toRow)
                .sorted(Comparator
                        .comparing((ProviderModelQuotaRow row) -> row.w1m().costUsd(), Comparator.reverseOrder())
                        .thenComparing(ProviderModelQuotaRow::providerName)
                        .thenComparing(ProviderModelQuotaRow::modelCode))
                .toList();

        providerKeyModels.sort(Comparator
                .comparing((ProviderKeyModelQuotaRow row) -> row.w1m().costUsd(), Comparator.reverseOrder())
                .thenComparing(ProviderKeyModelQuotaRow::providerName)
                .thenComparing(ProviderKeyModelQuotaRow::providerKeyName)
                .thenComparing(ProviderKeyModelQuotaRow::modelCode));

        List<AccountQuotaTrendPoint> trend = buildQuotaTrend(trendRows, trendSince, trendSpec);

        return new AccountQuotaDashboardResponse(
                now.format(TS_FMT),
                snap.grafanaQuotaEmbedUrl(),
                trendSpec.key(),
                total5h.toSummary(),
                total1w.toSummary(),
                total1m.toSummary(),
                providerModels,
                providerKeyModels,
                trend
        );
    }

    static QuotaTrendSpec resolveQuotaTrendSpec(String window) {
        if (window == null || window.isBlank()) {
            return new QuotaTrendSpec("5h", Duration.ofHours(5), 15, 1200L, HHMM_FMT);
        }
        return switch (window.trim()) {
            case "1w" -> new QuotaTrendSpec("1w", Duration.ofDays(7), 14, 43200L, MMDD_HHMM_FMT);
            case "1m" -> new QuotaTrendSpec("1m", Duration.ofDays(30), 15, 172800L, MMDD_FMT);
            default -> new QuotaTrendSpec("5h", Duration.ofHours(5), 15, 1200L, HHMM_FMT);
        };
    }

    private static List<AccountQuotaTrendPoint> buildQuotaTrend(
            List<AccountQuotaTrendAggRow> rows,
            LocalDateTime since,
            QuotaTrendSpec spec
    ) {
        int buckets = spec.buckets();
        BigDecimal[] costs = new BigDecimal[buckets];
        long[] uncached = new long[buckets];
        long[] cached = new long[buckets];
        long[] output = new long[buckets];
        long[] reqs = new long[buckets];
        for (int i = 0; i < buckets; i++) {
            costs[i] = BigDecimal.ZERO;
        }

        for (AccountQuotaTrendAggRow r : rows) {
            if (r.getBucketIndex() == null) {
                continue;
            }
            int idx = (int) Math.min(buckets - 1L, Math.max(0L, r.getBucketIndex()));
            long rawIn = r.getInputTokens() == null ? 0L : Math.max(0L, r.getInputTokens());
            long rawCached = r.getCachedInputTokens() == null ? 0L : Math.max(0L, r.getCachedInputTokens());
            long safeCached = Math.min(rawCached, rawIn);
            long safeUncached = Math.max(0L, rawIn - safeCached);
            long safeOut = r.getOutputTokens() == null ? 0L : Math.max(0L, r.getOutputTokens());
            long safeReq = r.getRequestCount() == null ? 0L : Math.max(0L, r.getRequestCount());
            BigDecimal safeCost = r.getCostUsd() == null ? BigDecimal.ZERO : r.getCostUsd().max(BigDecimal.ZERO);

            costs[idx] = costs[idx].add(safeCost);
            uncached[idx] += safeUncached;
            cached[idx] += safeCached;
            output[idx] += safeOut;
            reqs[idx] += safeReq;
        }

        List<AccountQuotaTrendPoint> result = new ArrayList<>(buckets);
        for (int i = 0; i < buckets; i++) {
            String label = (i == buckets - 1)
                    ? "现在"
                    : since.plusSeconds(i * spec.bucketSeconds()).format(spec.labelFmt());
            result.add(new AccountQuotaTrendPoint(
                    label,
                    TokenSettlementMath.normalizeDisplayDecimal(costs[i].setScale(6, RoundingMode.HALF_UP)),
                    uncached[i],
                    cached[i],
                    output[i],
                    reqs[i]
            ));
        }
        return result;
    }

    private static final class WindowAcc {
        private BigDecimal costUsd = BigDecimal.ZERO;
        private long inputTokens;
        private long cachedInputTokens;
        private long outputTokens;
        private long requestCount;

        static WindowAcc from(BigDecimal cost, Long in, Long cached, Long out, Long reqs) {
            WindowAcc acc = new WindowAcc();
            long safeIn = in == null ? 0L : Math.max(0L, in);
            long safeCached = cached == null ? 0L : Math.max(0L, Math.min(cached, safeIn));
            long safeOut = out == null ? 0L : Math.max(0L, out);
            long safeReq = reqs == null ? 0L : Math.max(0L, reqs);
            acc.costUsd = cost == null ? BigDecimal.ZERO : cost.max(BigDecimal.ZERO);
            acc.inputTokens = safeIn;
            acc.cachedInputTokens = safeCached;
            acc.outputTokens = safeOut;
            acc.requestCount = safeReq;
            return acc;
        }

        void add(WindowAcc other) {
            this.costUsd = this.costUsd.add(other.costUsd);
            this.inputTokens += other.inputTokens;
            this.cachedInputTokens += other.cachedInputTokens;
            this.outputTokens += other.outputTokens;
            this.requestCount += other.requestCount;
        }

        AccountQuotaWindowSummary toSummary() {
            long safeCached = Math.min(cachedInputTokens, inputTokens);
            long uncached = Math.max(0L, inputTokens - safeCached);
            long totalTokens = inputTokens + outputTokens;
            String hitRate = inputTokens == 0L
                    ? "0.0%"
                    : BigDecimal.valueOf(safeCached)
                            .multiply(BigDecimal.valueOf(100L))
                            .divide(BigDecimal.valueOf(inputTokens), 1, RoundingMode.HALF_UP)
                            .toPlainString() + "%";
            return new AccountQuotaWindowSummary(
                    TokenSettlementMath.normalizeDisplayDecimal(costUsd.setScale(6, RoundingMode.HALF_UP)),
                    inputTokens,
                    uncached,
                    safeCached,
                    outputTokens,
                    totalTokens,
                    hitRate,
                    requestCount
            );
        }
    }

    private static final class ProviderModelAcc {
        private final long providerId;
        private final String providerName;
        private final long modelId;
        private final String modelCode;
        private final String upstreamModel;
        private final BigDecimal inputPricePerMillion;
        private final BigDecimal cachedInputPricePerMillion;
        private final BigDecimal outputPricePerMillion;
        private final WindowAcc w5h = new WindowAcc();
        private final WindowAcc w1w = new WindowAcc();
        private final WindowAcc w1m = new WindowAcc();

        private ProviderModelAcc(
                long providerId,
                String providerName,
                long modelId,
                String modelCode,
                String upstreamModel,
                BigDecimal inputPricePerMillion,
                BigDecimal cachedInputPricePerMillion,
                BigDecimal outputPricePerMillion
        ) {
            this.providerId = providerId;
            this.providerName = providerName;
            this.modelId = modelId;
            this.modelCode = modelCode;
            this.upstreamModel = upstreamModel;
            this.inputPricePerMillion = inputPricePerMillion;
            this.cachedInputPricePerMillion = cachedInputPricePerMillion;
            this.outputPricePerMillion = outputPricePerMillion;
        }

        ProviderModelQuotaRow toRow() {
            return new ProviderModelQuotaRow(
                    providerId,
                    providerName,
                    modelId,
                    modelCode,
                    upstreamModel,
                    inputPricePerMillion,
                    cachedInputPricePerMillion,
                    outputPricePerMillion,
                    w5h.toSummary(),
                    w1w.toSummary(),
                    w1m.toSummary()
            );
        }
    }
}
