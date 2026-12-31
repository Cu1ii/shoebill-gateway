package com.shoebill.reporter;

import java.math.BigDecimal;

public record RequestMetricEvent(
        String modelCode,
        String groupName,
        String providerName,
        String providerKeyName,
        String disposition,
        String rejectReason,
        String triggerCondition,
        String outcomeClass,
        long queueWaitMs,
        long execDurationMs,
        boolean isUpstreamCompleted,
        BigDecimal costUsd,
        long inputTokens,
        long cachedInputTokens,
        long outputTokens
) {
    public RequestMetricEvent(
            String modelCode,
            String groupName,
            String providerName,
            String disposition,
            String rejectReason,
            String triggerCondition,
            String outcomeClass,
            long queueWaitMs,
            long execDurationMs,
            boolean isUpstreamCompleted
    ) {
        this(modelCode, groupName, providerName, "none", disposition, rejectReason, triggerCondition,
                outcomeClass, queueWaitMs, execDurationMs, isUpstreamCompleted, BigDecimal.ZERO, 0L, 0L, 0L);
    }

    public RequestMetricEvent(
            String modelCode,
            String groupName,
            String providerName,
            String disposition,
            String rejectReason,
            String triggerCondition,
            String outcomeClass,
            long queueWaitMs,
            long execDurationMs,
            boolean isUpstreamCompleted,
            BigDecimal costUsd
    ) {
        this(modelCode, groupName, providerName, "none", disposition, rejectReason, triggerCondition,
                outcomeClass, queueWaitMs, execDurationMs, isUpstreamCompleted, costUsd, 0L, 0L, 0L);
    }

    public RequestMetricEvent {
        modelCode = normalize(modelCode, "unknown");
        groupName = normalize(groupName, "unknown");
        providerName = normalize(providerName, "unknown");
        providerKeyName = normalize(providerKeyName, "none");
        disposition = normalize(disposition, "unknown");
        rejectReason = normalize(rejectReason, "none");
        triggerCondition = normalize(triggerCondition, "none");
        outcomeClass = normalize(outcomeClass, "unknown");
        costUsd = (costUsd == null || costUsd.compareTo(BigDecimal.ZERO) < 0) ? BigDecimal.ZERO : costUsd;
        inputTokens = Math.max(0L, inputTokens);
        cachedInputTokens = Math.max(0L, Math.min(cachedInputTokens, inputTokens));
        outputTokens = Math.max(0L, outputTokens);
    }

    private static String normalize(String v, String fallback) {
        return (v == null || v.isBlank()) ? fallback : v;
    }
}
