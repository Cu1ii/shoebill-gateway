package com.shoebill.consumption.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 推理域在请求终态与请求/尝试落库同事务发布的持久领域事件。
 */
public record TokenUsageRecorded(
        String eventId,
        String requestId,
        String requestedModel,
        String schedulingScope,
        Long userId,
        String userCode,
        String username,
        Long apiKeyId,
        String apiKeyCode,
        String keyPrefix,
        Long groupId,
        String groupCode,
        String groupName,
        String reasoningEffort,
        String disposition,
        String rejectReason,
        String triggerCondition,
        int httpStatus,
        String errorCode,
        long queueWaitMs,
        long execDurationMs,
        Boolean upstreamStopped,
        boolean success,
        String instanceId,
        LocalDateTime createTime,
        LocalDateTime finishTime,
        List<AttemptUsage> attempts
) {
    public TokenUsageRecorded {
        attempts = attempts == null ? List.of() : List.copyOf(attempts);
    }

    public record AttemptUsage(
            String attemptId,
            int attemptNo,
            Long supplierId,
            String supplierCode,
            String supplierName,
            Boolean supportsCancel,
            Long modelId,
            String modelCode,
            Long accountId,
            String accountCode,
            String accountName,
            String balanceScopeCode,
            String supplierType,
            boolean firstTokenReceived,
            String status,
            String failReason,
            Integer httpStatus,
            long inputTokens,
            long cachedInputTokens,
            long outputTokens,
            String userReservationId,
            String supplierReservationId,
            boolean feeKnown,
            LocalDateTime quotaWindowStartTime,
            LocalDateTime startTime,
            LocalDateTime finishTime
    ) {}
}
