package com.shoebill.consumption.internal.mapper.entity;

import java.math.BigDecimal;

public class ConsumptionDimensionAggRow {
    private Long requestCount;
    private Long totalInputTokens;
    private Long cachedInputTokens;
    private Long totalOutputTokens;
    private BigDecimal apiCostUsd;
    private BigDecimal userCostUsd;

    public Long getRequestCount() {
        return requestCount;
    }

    public void setRequestCount(Long requestCount) {
        this.requestCount = requestCount;
    }

    public Long getTotalInputTokens() {
        return totalInputTokens;
    }

    public void setTotalInputTokens(Long totalInputTokens) {
        this.totalInputTokens = totalInputTokens;
    }

    public Long getCachedInputTokens() {
        return cachedInputTokens;
    }

    public void setCachedInputTokens(Long cachedInputTokens) {
        this.cachedInputTokens = cachedInputTokens;
    }

    public Long getTotalOutputTokens() {
        return totalOutputTokens;
    }

    public void setTotalOutputTokens(Long totalOutputTokens) {
        this.totalOutputTokens = totalOutputTokens;
    }

    public BigDecimal getApiCostUsd() {
        return apiCostUsd;
    }

    public void setApiCostUsd(BigDecimal apiCostUsd) {
        this.apiCostUsd = apiCostUsd;
    }

    public BigDecimal getUserCostUsd() {
        return userCostUsd;
    }

    public void setUserCostUsd(BigDecimal userCostUsd) {
        this.userCostUsd = userCostUsd;
    }
}
