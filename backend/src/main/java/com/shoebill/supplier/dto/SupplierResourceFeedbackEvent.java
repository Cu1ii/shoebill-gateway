package com.shoebill.supplier.dto;

import java.time.LocalDateTime;

/**
 * 供应商资源反馈事件契约。
 * <p>承载一次上游调用尝试（requestId + attemptId）的资源侧反馈，包含账号与余额作用域、错误分类
 * （见本类 CAT_* 常量）、影响范围 scope、是否已收到首 Token、上游建议重试等待秒数及发生时间，
 * 供下游健康度统计、冷却/熔断与资源池维护消费。</p>
 */
public record SupplierResourceFeedbackEvent(
        String eventId,
        String requestId,
        String attemptId,
        long supplierId,
        String supplierCode,
        long modelId,
        String modelCode,
        long accountId,
        String accountCode,
        String balanceScopeCode,
        String errorCategory,
        String scope,
        boolean firstTokenReceived,
        Long retryAfterSeconds,
        LocalDateTime occurredTime
) {
    public static final String CAT_AUTH_FAILED = "AUTH_FAILED";
    public static final String CAT_ACCOUNT_429 = "ACCOUNT_429";
    public static final String CAT_MODEL_OR_UNKNOWN_429 = "MODEL_OR_UNKNOWN_429";
    public static final String CAT_INSUFFICIENT_BALANCE = "INSUFFICIENT_BALANCE";
    public static final String CAT_QUOTA_EXHAUSTED = "QUOTA_EXHAUSTED";
    public static final String CAT_CONNECT_OR_STREAM_ABORT = "CONNECT_OR_STREAM_ABORT";
    public static final String CAT_SUCCESS = "SUCCESS";
}
