package com.shoebill.inference.internal.service;

import com.shoebill.supplier.SupplierResourceFeedbackEvent;
import java.net.http.HttpHeaders;
import java.util.Locale;

/**
 * 上游错误分类器：决定首 Token 前是否允许 Failover，以及反馈给 supplier 的故障类别。
 */
public final class UpstreamErrorClassifier {

    private UpstreamErrorClassifier() {}

    public record ErrorClassification(
            boolean failoverAllowedPreFirstToken,
            String feedbackCategory,
            boolean triggerModel429Downscale,
            int externalHttpStatus,
            String externalErrorCode,
            String rejectReason,
            Long retryAfterSeconds
    ) {}

    public static ErrorClassification classifyHttp(int statusCode, HttpHeaders headers, String body) {
        String lower = body == null ? "" : body.toLowerCase(Locale.ROOT);
        Long retryAfter = parseRetryAfter(headers);

        if (statusCode == 401 || statusCode == 403) {
            if (lower.contains("quota") || lower.contains("exhausted")) {
                return new ErrorClassification(
                        true, SupplierResourceFeedbackEvent.CAT_QUOTA_EXHAUSTED, false,
                        502, "300002", "upstream_error", retryAfter);
            }
            if (lower.contains("insufficient_balance") || lower.contains("balance")) {
                return new ErrorClassification(
                        true, SupplierResourceFeedbackEvent.CAT_INSUFFICIENT_BALANCE, false,
                        502, "300002", "upstream_error", retryAfter);
            }
            return new ErrorClassification(
                    true, SupplierResourceFeedbackEvent.CAT_AUTH_FAILED, false,
                    502, "300002", "upstream_error", null);
        }

        if (statusCode == 429) {
            if (lower.contains("insufficient_quota") || lower.contains("quota_exhausted")
                    || lower.contains("usage_limit") || lower.contains("billing")) {
                return new ErrorClassification(
                        true, SupplierResourceFeedbackEvent.CAT_QUOTA_EXHAUSTED, false,
                        429, "300001", "upstream_429", retryAfter);
            }
            if (lower.contains("insufficient_balance")) {
                return new ErrorClassification(
                        true, SupplierResourceFeedbackEvent.CAT_INSUFFICIENT_BALANCE, false,
                        429, "300001", "upstream_429", retryAfter);
            }
            boolean isAccountScoped = lower.contains("account_rate_limit")
                    || lower.contains("account_429")
                    || lower.contains("key_rate_limit")
                    || (headers != null && headers.firstValue("X-RateLimit-Scope")
                            .map(v -> "account".equalsIgnoreCase(v.trim())).orElse(false));
            if (isAccountScoped) {
                return new ErrorClassification(
                        true, SupplierResourceFeedbackEvent.CAT_ACCOUNT_429, false,
                        429, "300001", "upstream_429", retryAfter);
            }
            // 模型级、供应商级或范围不明的 429：不切换，走模型并发降容
            return new ErrorClassification(
                    false, SupplierResourceFeedbackEvent.CAT_MODEL_OR_UNKNOWN_429, true,
                    429, "300001", "upstream_429", retryAfter);
        }

        if (statusCode >= 500) {
            // 502/503/504 视为瞬时建连/不可用类上游异常；无法判定范围的 500 不自动切换
            boolean transientGatewayErr = (statusCode == 502 || statusCode == 503 || statusCode == 504)
                    || lower.contains("overloaded") || lower.contains("temporarily_unavailable");
            return new ErrorClassification(
                    transientGatewayErr,
                    SupplierResourceFeedbackEvent.CAT_CONNECT_OR_STREAM_ABORT,
                    false,
                    502, "300002", "upstream_error", retryAfter);
        }

        // 400 等参数错误：不切换、不影响账号健康
        return new ErrorClassification(false, "CLIENT_PARAM_ERROR", false, 502, "300002", "upstream_error", null);
    }

    public static ErrorClassification classifyTransportFailure(Throwable error) {
        return new ErrorClassification(
                true, SupplierResourceFeedbackEvent.CAT_CONNECT_OR_STREAM_ABORT, false,
                502, "300002", "upstream_error", null);
    }

    private static Long parseRetryAfter(HttpHeaders headers) {
        if (headers == null) return null;
        String raw = headers.firstValue("Retry-After").orElse(null);
        if (raw == null || raw.isBlank()) return null;
        try {
            long sec = Long.parseLong(raw.trim());
            return sec > 0L ? sec : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }
}
