package com.shoebill.consumption.internal.mapper.entity;

import java.math.BigDecimal;

public class AccountQuotaTrendAggRow {
    private Long bucketIndex;
    private Long requestCount;
    private Long inputTokens;
    private Long cachedInputTokens;
    private Long outputTokens;
    private BigDecimal costUsd;

    public Long getBucketIndex() {
        return bucketIndex;
    }

    public void setBucketIndex(Long bucketIndex) {
        this.bucketIndex = bucketIndex;
    }

    public Long getRequestCount() {
        return requestCount;
    }

    public void setRequestCount(Long requestCount) {
        this.requestCount = requestCount;
    }

    public Long getInputTokens() {
        return inputTokens;
    }

    public void setInputTokens(Long inputTokens) {
        this.inputTokens = inputTokens;
    }

    public Long getCachedInputTokens() {
        return cachedInputTokens;
    }

    public void setCachedInputTokens(Long cachedInputTokens) {
        this.cachedInputTokens = cachedInputTokens;
    }

    public Long getOutputTokens() {
        return outputTokens;
    }

    public void setOutputTokens(Long outputTokens) {
        this.outputTokens = outputTokens;
    }

    public BigDecimal getCostUsd() {
        return costUsd;
    }

    public void setCostUsd(BigDecimal costUsd) {
        this.costUsd = costUsd;
    }
}
