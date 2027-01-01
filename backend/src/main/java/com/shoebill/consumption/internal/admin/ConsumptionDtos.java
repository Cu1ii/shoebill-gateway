package com.shoebill.consumption.internal.admin;

import java.math.BigDecimal;
import java.util.List;

public final class ConsumptionDtos {
    private ConsumptionDtos() {}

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
            Boolean supportsCancel,
            String requestedModel,
            String settlementStatus,
            int attemptCount
    ) {}

    public record UsageRecordsPageDto(
            List<UsageRecordDto> items,
            long total,
            int page,
            int pageSize
    ) {}

    public record AttemptSettlementDto(
            long id,
            String eventId,
            String requestId,
            String attemptId,
            String settlementKey,
            Long supplierId,
            String supplierCode,
            Long modelId,
            String modelCode,
            Long accountId,
            String accountCode,
            String supplierType,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion,
            BigDecimal priceMultiplier,
            long inputTokens,
            long cachedInputTokens,
            long outputTokens,
            boolean zeroOutputWaived,
            BigDecimal apiCostUsd,
            BigDecimal userCostUsd,
            BigDecimal overageUsd,
            boolean feeKnown,
            String settlementStatus,
            String reconcileNote,
            String createTime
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

    public record ConsumptionPeriodSummaryDto(
            long requestCount,
            long totalInputTokens,
            long cachedInputTokens,
            long totalOutputTokens,
            BigDecimal apiCostUsd,
            BigDecimal userCostUsd
    ) {}

    public record ConsumptionAnalyticsResponse(
            String startTime,
            String endTime,
            String previousStartTime,
            String previousEndTime,
            ConsumptionPeriodSummaryDto current,
            ConsumptionPeriodSummaryDto previous,
            String requestDeltaPercent,
            String costDeltaPercent
    ) {}

    public record ReconcileReq(
            Long inputTokens,
            Long cachedInputTokens,
            Long outputTokens,
            String note
    ) {}
}
