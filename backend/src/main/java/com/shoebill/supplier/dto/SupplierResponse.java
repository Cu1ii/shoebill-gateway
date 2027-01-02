package com.shoebill.supplier.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;

/**
 * 单次上游调用响应语义流契约。所有事件携带本次尝试 {@code attemptId}。
 * 未知用量时 {@link Terminal#usageOrNull()} 必须为 {@code null}，严禁填 0。
 */
public sealed interface SupplierResponse permits
        SupplierResponse.Started,
        SupplierResponse.TextDelta,
        SupplierResponse.ReasoningDelta,
        SupplierResponse.ToolCallDelta,
        SupplierResponse.StructuredResult,
        SupplierResponse.FirstValidOutput,
        SupplierResponse.Usage,
        SupplierResponse.Terminal {

    String attemptId();

    enum TerminalStatus {
        COMPLETED,
        FAILED,
        CANCELLED
    }

    enum ErrorCategory {
        NONE,
        AUTH_FAILED,
        ACCOUNT_429,
        MODEL_429,
        INSUFFICIENT_BALANCE,
        QUOTA_EXHAUSTED,
        CREDENTIAL_UNAVAILABLE,
        UPSTREAM_5XX,
        TRANSPORT_ERROR,
        CLIENT_PARAM_ERROR,
        CANCELLED,
        TIMEOUT;

        public boolean isFailoverEligiblePreFirstOutput() {
            return switch (this) {
                case AUTH_FAILED,
                     ACCOUNT_429,
                     INSUFFICIENT_BALANCE,
                     QUOTA_EXHAUSTED,
                     CREDENTIAL_UNAVAILABLE,
                     TRANSPORT_ERROR -> true;
                case UPSTREAM_5XX -> true;
                default -> false;
            };
        }
    }

    enum ImpactScope {
        ACCOUNT,
        SUPPLIER,
        REQUEST
    }

    record Started(String attemptId) implements SupplierResponse {}

    record TextDelta(String attemptId, String text) implements SupplierResponse {}

    record ReasoningDelta(String attemptId, String text) implements SupplierResponse {}

    record ToolCallDelta(
            String attemptId,
            int index,
            String id,
            String name,
            String argumentsDelta
    ) implements SupplierResponse {}

    record StructuredResult(String attemptId, JsonNode payload) implements SupplierResponse {}

    record FirstValidOutput(String attemptId) implements SupplierResponse {}

    record Usage(
            String attemptId,
            long inputTokens,
            long cachedInputTokens,
            long outputTokens,
            long reasoningTokens,
            boolean complete
    ) implements SupplierResponse {}

    record Terminal(
            String attemptId,
            TerminalStatus status,
            Usage usageOrNull,
            boolean sentToUpstream,
            boolean validOutputProduced,
            ErrorCategory category,
            ImpactScope scope,
            Duration retryAfter,
            int upstreamHttpStatus,
            String finishReason,
            String detailMessage
    ) implements SupplierResponse {}
}
