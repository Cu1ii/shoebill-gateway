package com.shoebill.gateway.admin;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AdminDtos {
    private AdminDtos() {}

    public record UserGroupDto(
            long id,
            String name,
            @JsonProperty("isDefault") boolean isDefault,
            long defaultUserQueueLimit,
            long memberCount,
            String createTime,
            String updateTime
    ) {}

    public record GroupUpsertReq(
            String name,
            Long defaultUserQueueLimit
    ) {}

    public record GroupModelAllocationDto(
            long id,
            long groupId,
            String groupName,
            long modelId,
            String modelCode,
            Integer capacityPercent,
            Long userConcurrencyLimit,
            Long userQueueLimit
    ) {}

    public record UpsertGroupModelItemReq(
            Long groupId,
            Integer capacityPercent,
            Long userConcurrencyLimit,
            Long userQueueLimit
    ) {}

    public record UpsertGroupModelsReq(
            Long modelId,
            List<UpsertGroupModelItemReq> items
    ) {}

    public record ProviderKeyDto(
            long id,
            long providerId,
            String name,
            String keyMask,
            String status,
            String createTime
    ) {
        public ProviderKeyDto(long id, long providerId, String keyMask, String status, String createTime) {
            this(id, providerId, "", keyMask, status, createTime);
        }
    }

    public record ProviderDto(
            long id,
            String name,
            String baseUrl,
            boolean supportsCancel,
            String status,
            List<ProviderKeyDto> keys,
            String createTime
    ) {}

    public record ProviderCreateReq(
            String name,
            String baseUrl,
            Boolean supportsCancel
    ) {}

    public record ProviderUpdateReq(
            String name,
            String baseUrl,
            Boolean supportsCancel,
            String status
    ) {}

    public record ProviderKeyCreateReq(
            String apiKey,
            String name
    ) {
        public ProviderKeyCreateReq(String apiKey) {
            this(apiKey, null);
        }
    }

    public record StatusUpdateReq(
            String status
    ) {}

    public record ModelConfigDto(
            long id,
            String modelCode,
            String upstreamModel,
            long providerId,
            String providerName,
            boolean supportsCancel,
            long totalConcurrency,
            Long totalRpm,
            Long totalTpm,
            long defaultUserConcurrency,
            long maxOutputTokens,
            long maxExecSeconds,
            long maxWaitSeconds,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion,
            String backoffFactor,
            String status
    ) {}

    public record ModelUpsertReq(
            String modelCode,
            String upstreamModel,
            Long providerId,
            Long totalConcurrency,
            Long totalRpm,
            Long totalTpm,
            Long defaultUserConcurrency,
            Long maxOutputTokens,
            Long maxExecSeconds,
            Long maxWaitSeconds,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion,
            String status
    ) {}

    public record ApiKeyItemDto(
            long id,
            long userId,
            String name,
            String keyPrefix,
            String status,
            String createTime,
            String lastUsedTime
    ) {}

    public record CreateKeyReq(
            Long userId,
            String name
    ) {}

    public record CreateKeyResp(
            ApiKeyItemDto key,
            String plainKey
    ) {}

    public record UserItemDto(
            long id,
            String username,
            long groupId,
            String groupName,
            String status,
            String quotaPeriod,
            BigDecimal quotaLimit,
            BigDecimal quotaUsed,
            String quotaWindowStartTime,
            String nextResetTime,
            List<ApiKeyItemDto> keys
    ) {}

    public record UserCreateReq(
            String username,
            Long groupId,
            String quotaPeriod,
            BigDecimal quotaLimit
    ) {}

    public record UserUpdateReq(
            Long groupId,
            String status,
            String quotaPeriod,
            BigDecimal quotaLimit,
            Boolean resetWindow
    ) {}

    public record UsageRecordDto(
            long id,
            String requestId,
            String createTime,
            String finishTime,
            Long userId,
            String username,
            Long apiKeyId,
            String keyPrefix,
            Long groupId,
            String groupName,
            Long modelId,
            String modelCode,
            String providerName,
            String reasoningEffort,
            String disposition,
            String rejectReason,
            String triggerCondition,
            int httpStatus,
            String errorCode,
            long queueWaitMs,
            long execDurationMs,
            long promptTokens,
            long cachedPromptTokens,
            long completionTokens,
            BigDecimal costUsd,
            Boolean upstreamStopped,
            Boolean supportsCancel
    ) {}

    public record UsageRecordsPageDto(
            List<UsageRecordDto> items,
            long total,
            int page,
            int pageSize
    ) {}

    public record GatewaySettingsDto(
            @JsonProperty("service_qps_limit") Long serviceQpsLimit,
            @JsonProperty("grafana_embed_url") String grafanaEmbedUrl,
            @JsonProperty("grafana_quota_embed_url") String grafanaQuotaEmbedUrl,
            @JsonProperty("default_max_exec_seconds") Long defaultMaxExecSeconds,
            @JsonProperty("default_max_wait_seconds") Long defaultMaxWaitSeconds,
            @JsonProperty("default_user_queue_limit") Long defaultUserQueueLimit,
            @JsonProperty("non_cancellable_hard_cap_seconds") Long nonCancellableHardCapSeconds,
            @JsonProperty("starvation_protect_seconds") Long starvationProtectSeconds,
            String instanceId,
            boolean adminTokenConfigured
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = false)
    public record SettingsUpdateReq(
            @JsonProperty("service_qps_limit") Long serviceQpsLimit,
            @JsonProperty("grafana_embed_url") String grafanaEmbedUrl,
            @JsonProperty("grafana_quota_embed_url") String grafanaQuotaEmbedUrl,
            @JsonProperty("default_max_exec_seconds") Long defaultMaxExecSeconds,
            @JsonProperty("default_max_wait_seconds") Long defaultMaxWaitSeconds,
            @JsonProperty("default_user_queue_limit") Long defaultUserQueueLimit,
            @JsonProperty("non_cancellable_hard_cap_seconds") Long nonCancellableHardCapSeconds,
            @JsonProperty("starvation_protect_seconds") Long starvationProtectSeconds
    ) {
        public Map<String, Object> toMap() {
            Map<String, Object> values = new LinkedHashMap<>();
            if (serviceQpsLimit != null) {
                values.put("service_qps_limit", serviceQpsLimit);
            }
            if (grafanaEmbedUrl != null) {
                values.put("grafana_embed_url", grafanaEmbedUrl);
            }
            if (grafanaQuotaEmbedUrl != null) {
                values.put("grafana_quota_embed_url", grafanaQuotaEmbedUrl);
            }
            if (defaultMaxExecSeconds != null) {
                values.put("default_max_exec_seconds", defaultMaxExecSeconds);
            }
            if (defaultMaxWaitSeconds != null) {
                values.put("default_max_wait_seconds", defaultMaxWaitSeconds);
            }
            if (defaultUserQueueLimit != null) {
                values.put("default_user_queue_limit", defaultUserQueueLimit);
            }
            if (nonCancellableHardCapSeconds != null) {
                values.put("non_cancellable_hard_cap_seconds", nonCancellableHardCapSeconds);
            }
            if (starvationProtectSeconds != null) {
                values.put("starvation_protect_seconds", starvationProtectSeconds);
            }
            return values;
        }
    }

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

    public record AccountQuotaWindowSummary(
            BigDecimal costUsd,
            long inputTokens,
            long uncachedInputTokens,
            long cachedInputTokens,
            long outputTokens,
            long totalTokens,
            String cacheHitRate,
            long requestCount
    ) {}

    public record ProviderModelQuotaRow(
            long providerId,
            String providerName,
            long modelId,
            String modelCode,
            String upstreamModel,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion,
            AccountQuotaWindowSummary w5h,
            AccountQuotaWindowSummary w1w,
            AccountQuotaWindowSummary w1m
    ) {}

    public record ProviderKeyModelQuotaRow(
            long providerId,
            String providerName,
            Long providerKeyId,
            String providerKeyName,
            String providerKeyMask,
            long modelId,
            String modelCode,
            AccountQuotaWindowSummary w5h,
            AccountQuotaWindowSummary w1w,
            AccountQuotaWindowSummary w1m
    ) {}

    public record AccountQuotaTrendPoint(
            String label,
            BigDecimal costUsd,
            long uncachedInputTokens,
            long cachedInputTokens,
            long outputTokens,
            long requestCount
    ) {}

    public record AccountQuotaDashboardResponse(
            String updatedTime,
            String grafanaQuotaEmbedUrl,
            String activeWindow,
            AccountQuotaWindowSummary summary5h,
            AccountQuotaWindowSummary summary1w,
            AccountQuotaWindowSummary summary1m,
            List<ProviderModelQuotaRow> providerModels,
            List<ProviderKeyModelQuotaRow> providerKeyModels,
            List<AccountQuotaTrendPoint> trend
    ) {}
}
