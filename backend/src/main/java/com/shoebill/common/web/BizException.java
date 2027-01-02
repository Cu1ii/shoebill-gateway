package com.shoebill.common.web;

import java.math.BigDecimal;

/**
 * 业务异常，封装期望返回给客户端的 HTTP 状态码、6 位业务错误码及公开提示信息。
 * 可额外携带额度不足场景的剩余配额与重置时间；由全局异常处理器转换为 {@link ApiErrorResponse}，
 * 其中 {@code publicMessage} 会同时作为异常消息并直接暴露给调用方，不应包含内部敏感信息。
 */
public class BizException extends RuntimeException {
    private final int httpStatus;
    private final String code;
    private final String publicMessage;
    private final BigDecimal remainingQuotaUsd;
    private final String resetTime;

    public BizException(int httpStatus, String code, String publicMessage) {
        this(httpStatus, code, publicMessage, null, null);
    }

    public BizException(
            int httpStatus,
            String code,
            String publicMessage,
            BigDecimal remainingQuotaUsd,
            String resetTime
    ) {
        super(publicMessage);
        this.httpStatus = httpStatus;
        this.code = code;
        this.publicMessage = publicMessage;
        this.remainingQuotaUsd = remainingQuotaUsd;
        this.resetTime = resetTime;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getCode() {
        return code;
    }

    public String getPublicMessage() {
        return publicMessage;
    }

    public BigDecimal getRemainingQuotaUsd() {
        return remainingQuotaUsd;
    }

    public String getResetTime() {
        return resetTime;
    }
}
