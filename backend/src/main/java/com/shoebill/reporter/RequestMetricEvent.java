package com.shoebill.reporter;

import java.math.BigDecimal;

public record RequestMetricEvent(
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
        this(modelCode, groupName, providerName, disposition, rejectReason, triggerCondition,
                outcomeClass, queueWaitMs, execDurationMs, isUpstreamCompleted, BigDecimal.ZERO);
    }

    public RequestMetricEvent {
        modelCode = normalize(modelCode, "unknown");
        groupName = normalize(groupName, "unknown");
        providerName = normalize(providerName, "unknown");
        disposition = normalize(disposition, "unknown");
        rejectReason = normalize(rejectReason, "none");
        triggerCondition = normalize(triggerCondition, "none");
        outcomeClass = normalize(outcomeClass, "unknown");
        costUsd = (costUsd == null || costUsd.compareTo(BigDecimal.ZERO) < 0) ? BigDecimal.ZERO : costUsd;
    }

    private static String normalize(String v, String fallback) {
        return (v == null || v.isBlank()) ? fallback : v;
    }
}
