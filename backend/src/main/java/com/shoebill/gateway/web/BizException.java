package com.shoebill.gateway.web;

import java.math.BigDecimal;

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
