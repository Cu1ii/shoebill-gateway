package com.shoebill.supplier;

import java.time.LocalDateTime;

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
