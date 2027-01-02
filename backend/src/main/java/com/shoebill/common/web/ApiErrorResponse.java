package com.shoebill.common.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;

/**
 * 网关统一 API 错误响应体，外层固定包含 {@code error} 对象。
 * {@code code} 对应 6 位业务错误码（见 {@code GatewayErrorCodes}），{@code message} 为可直接对外展示的安全提示；
 * 序列化时忽略 {@code null} 字段，额度不足场景可附带剩余美元配额（{@code remaining_quota_usd}）与重置时间（{@code reset_time}）。
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiErrorResponse(ErrorDetail error) {

    public static ApiErrorResponse of(String code, String message) {
        return new ApiErrorResponse(new ErrorDetail(code, message, null, null));
    }

    public static ApiErrorResponse insufficientQuota(
            String code,
            String message,
            BigDecimal remainingQuotaUsd,
            String resetTime
    ) {
        return new ApiErrorResponse(new ErrorDetail(code, message, remainingQuotaUsd, resetTime));
    }

    /**
     * 错误详情：业务错误码、对外提示信息及可选的配额剩余量与重置时间；可选字段为空时不输出到 JSON。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ErrorDetail(
            String code,
            String message,
            @JsonProperty("remaining_quota_usd") BigDecimal remainingQuotaUsd,
            @JsonProperty("reset_time") String resetTime
    ) {}
}
