package com.shoebill.reporter.dto;

import java.math.BigDecimal;

/**
 * 单次请求指标事件，记录模型、分组、供应商与密钥归属、处置结果、排队与执行耗时、上游完成状态及费用和 Token 用量。
 * 构造时会规范化空文本、负费用与非法 Token 计数，保证指标口径一致。
 */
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
    /** 简化构造器：默认供应商密钥名为 {@code none}，费用与 Token 用量为零。 */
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

    /** 简化构造器：默认供应商密钥名为 {@code none}、Token 用量为零，仅指定费用。 */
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

    /** 紧凑构造器：填充文本默认值，并将负费用、负 Token 及超范围缓存 Token 收敛到合法区间。 */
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
