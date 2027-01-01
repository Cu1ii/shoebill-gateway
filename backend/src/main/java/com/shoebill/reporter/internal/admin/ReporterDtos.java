package com.shoebill.reporter.internal.admin;

import java.math.BigDecimal;
import java.util.List;

public final class ReporterDtos {
    private ReporterDtos() {}

    public record DashboardLiveResponse(
            String updatedTime,
            long onlineInstances,
            boolean dependencyDegraded,
            String grafanaEmbedUrl,
            DashboardKpiSummary kpis,
            List<DashboardTrendPoint> trend,
            List<DashboardModelLive> models,
            List<DashboardUserLiveRow> users
    ) {}

    public record DashboardKpiSummary(
            long totalRequests,
            String requestsPerSecond,
            String deltaPercent,
            String prdSuccessRate,
            long rateLimitedTotal,
            long queuedAllowedCount,
            long queueTimeoutCount,
            long serviceQpsRejectCount,
            long overTpmCount,
            long upstream429Count,
            long insufficientQuotaCount,
            String execP99Seconds,
            String execAvgSeconds,
            String execP95Seconds,
            long execTimeoutCount,
            long totalPromptTokens,
            long totalCachedPromptTokens,
            String cacheHitRate,
            BigDecimal totalCostUsd
    ) {}

    public record DashboardTrendPoint(
            String label,
            long directAllow,
            long queuedAllow,
            long upstream429,
            long gateway429,
            long quota403
    ) {}

    public record DashboardModelLive(
            long modelId,
            String modelCode,
            long configuredConc,
            long availableConc,
            long activeConc,
            String backoffFactor,
            String backoffRecoverHint,
            long queuedCount,
            List<DashboardGroupSlice> groups
    ) {}

    public record DashboardGroupSlice(
            long groupId,
            String groupName,
            long activeConc,
            long configuredConc,
            long availableConc,
            long queuedCount
    ) {}

    public record DashboardUserLiveRow(
            long userId,
            String username,
            long groupId,
            String groupName,
            long modelId,
            String modelCode,
            long activeConcurrency,
            long userConcurrencyLimit,
            long queuedCount,
            long userQueueLimit,
            String triggerState,
            boolean starvationReserved
    ) {}
}
