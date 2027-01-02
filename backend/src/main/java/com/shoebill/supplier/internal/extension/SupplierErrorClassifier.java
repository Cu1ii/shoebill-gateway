package com.shoebill.supplier.internal.extension;

import com.shoebill.supplier.dto.SupplierResponse.ErrorCategory;
import com.shoebill.supplier.dto.SupplierResponse.ImpactScope;
import com.shoebill.supplier.internal.extension.ExtensionModels.UpstreamErrorResult;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.Locale;

/**
 * 供应商错误分类器（迁入 supplier 域）：统一输出错误类别、影响范围与 retryAfter 提示。
 */
public final class SupplierErrorClassifier {

    private SupplierErrorClassifier() {}

    public static UpstreamErrorResult classifyHttp(int statusCode, HttpHeaders headers, String body) {
        String lower = body == null ? "" : body.toLowerCase(Locale.ROOT);
        Duration retryAfter = parseRetryAfter(headers);

        if (statusCode == 401 || statusCode == 403) {
            if (lower.contains("quota") || lower.contains("exhausted")) {
                return new UpstreamErrorResult(
                        ErrorCategory.QUOTA_EXHAUSTED, ImpactScope.ACCOUNT, true,
                        retryAfter, statusCode, "Upstream quota exhausted");
            }
            if (lower.contains("insufficient_balance") || lower.contains("balance")) {
                return new UpstreamErrorResult(
                        ErrorCategory.INSUFFICIENT_BALANCE, ImpactScope.ACCOUNT, true,
                        retryAfter, statusCode, "Upstream balance insufficient");
            }
            return new UpstreamErrorResult(
                    ErrorCategory.AUTH_FAILED, ImpactScope.ACCOUNT, true,
                    null, statusCode, "Upstream authentication failed");
        }

        if (statusCode == 429) {
            if (lower.contains("insufficient_quota") || lower.contains("quota_exhausted")
                    || lower.contains("usage_limit") || lower.contains("billing")) {
                return new UpstreamErrorResult(
                        ErrorCategory.QUOTA_EXHAUSTED, ImpactScope.ACCOUNT, true,
                        retryAfter, statusCode, "Upstream quota exhausted");
            }
            if (lower.contains("insufficient_balance")) {
                return new UpstreamErrorResult(
                        ErrorCategory.INSUFFICIENT_BALANCE, ImpactScope.ACCOUNT, true,
                        retryAfter, statusCode, "Upstream balance insufficient");
            }
            boolean isAccountScoped = lower.contains("account_rate_limit")
                    || lower.contains("account_429")
                    || lower.contains("key_rate_limit")
                    || (headers != null && headers.firstValue("X-RateLimit-Scope")
                            .map(v -> "account".equalsIgnoreCase(v.trim())).orElse(false));
            if (isAccountScoped) {
                return new UpstreamErrorResult(
                        ErrorCategory.ACCOUNT_429, ImpactScope.ACCOUNT, true,
                        retryAfter, statusCode, "Account rate limit exceeded");
            }
            return new UpstreamErrorResult(
                    ErrorCategory.MODEL_429, ImpactScope.SUPPLIER, false,
                    retryAfter, statusCode, "Upstream model/supplier rate limit");
        }

        if (statusCode >= 500) {
            boolean transientGatewayErr = (statusCode == 502 || statusCode == 503 || statusCode == 504)
                    || lower.contains("overloaded") || lower.contains("temporarily_unavailable");
            return new UpstreamErrorResult(
                    ErrorCategory.UPSTREAM_5XX, ImpactScope.SUPPLIER, transientGatewayErr,
                    retryAfter, statusCode, "Upstream server error: " + statusCode);
        }

        return new UpstreamErrorResult(
                ErrorCategory.CLIENT_PARAM_ERROR, ImpactScope.REQUEST, false,
                null, statusCode, "Upstream rejected request: " + statusCode);
    }

    public static UpstreamErrorResult classifyTransportFailure(Throwable error) {
        return new UpstreamErrorResult(
                ErrorCategory.TRANSPORT_ERROR, ImpactScope.ACCOUNT, true,
                null, 0, error == null ? "Transport failure" : safeMessage(error.getMessage()));
    }

    private static Duration parseRetryAfter(HttpHeaders headers) {
        if (headers == null) {
            return null;
        }
        String raw = headers.firstValue("Retry-After").orElse(null);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            long sec = Long.parseLong(raw.trim());
            return sec > 0L ? Duration.ofSeconds(sec) : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String safeMessage(String msg) {
        if (msg == null || msg.isBlank()) {
            return "Transport failure";
        }
        return msg.length() > 200 ? msg.substring(0, 200) : msg;
    }
}
