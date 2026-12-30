package com.shoebill.gateway.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;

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

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ErrorDetail(
            String code,
            String message,
            @JsonProperty("remaining_quota_usd") BigDecimal remainingQuotaUsd,
            @JsonProperty("reset_time") String resetTime
    ) {}
}
