package com.shoebill.consumption.internal.mapper.entity;

import java.math.BigDecimal;

public class ProviderModelWindowAggRow {
    private Long providerId;
    private Long providerKeyId;
    private String providerKeyName;
    private Long modelId;
    private String modelCode;

    private Long requests5h;
    private Long inputTokens5h;
    private Long cachedInputTokens5h;
    private Long outputTokens5h;
    private BigDecimal costUsd5h;

    private Long requests1w;
    private Long inputTokens1w;
    private Long cachedInputTokens1w;
    private Long outputTokens1w;
    private BigDecimal costUsd1w;

    private Long requests1m;
    private Long inputTokens1m;
    private Long cachedInputTokens1m;
    private Long outputTokens1m;
    private BigDecimal costUsd1m;

    public Long getProviderId() {
        return providerId;
    }

    public void setProviderId(Long providerId) {
        this.providerId = providerId;
    }

    public Long getProviderKeyId() {
        return providerKeyId;
    }

    public void setProviderKeyId(Long providerKeyId) {
        this.providerKeyId = providerKeyId;
    }

    public String getProviderKeyName() {
        return providerKeyName;
    }

    public void setProviderKeyName(String providerKeyName) {
        this.providerKeyName = providerKeyName;
    }

    public Long getModelId() {
        return modelId;
    }

    public void setModelId(Long modelId) {
        this.modelId = modelId;
    }

    public String getModelCode() {
        return modelCode;
    }

    public void setModelCode(String modelCode) {
        this.modelCode = modelCode;
    }

    public Long getRequests5h() {
        return requests5h;
    }

    public void setRequests5h(Long requests5h) {
        this.requests5h = requests5h;
    }

    public Long getInputTokens5h() {
        return inputTokens5h;
    }

    public void setInputTokens5h(Long inputTokens5h) {
        this.inputTokens5h = inputTokens5h;
    }

    public Long getCachedInputTokens5h() {
        return cachedInputTokens5h;
    }

    public void setCachedInputTokens5h(Long cachedInputTokens5h) {
        this.cachedInputTokens5h = cachedInputTokens5h;
    }

    public Long getOutputTokens5h() {
        return outputTokens5h;
    }

    public void setOutputTokens5h(Long outputTokens5h) {
        this.outputTokens5h = outputTokens5h;
    }

    public BigDecimal getCostUsd5h() {
        return costUsd5h;
    }

    public void setCostUsd5h(BigDecimal costUsd5h) {
        this.costUsd5h = costUsd5h;
    }

    public Long getRequests1w() {
        return requests1w;
    }

    public void setRequests1w(Long requests1w) {
        this.requests1w = requests1w;
    }

    public Long getInputTokens1w() {
        return inputTokens1w;
    }

    public void setInputTokens1w(Long inputTokens1w) {
        this.inputTokens1w = inputTokens1w;
    }

    public Long getCachedInputTokens1w() {
        return cachedInputTokens1w;
    }

    public void setCachedInputTokens1w(Long cachedInputTokens1w) {
        this.cachedInputTokens1w = cachedInputTokens1w;
    }

    public Long getOutputTokens1w() {
        return outputTokens1w;
    }

    public void setOutputTokens1w(Long outputTokens1w) {
        this.outputTokens1w = outputTokens1w;
    }

    public BigDecimal getCostUsd1w() {
        return costUsd1w;
    }

    public void setCostUsd1w(BigDecimal costUsd1w) {
        this.costUsd1w = costUsd1w;
    }

    public Long getRequests1m() {
        return requests1m;
    }

    public void setRequests1m(Long requests1m) {
        this.requests1m = requests1m;
    }

    public Long getInputTokens1m() {
        return inputTokens1m;
    }

    public void setInputTokens1m(Long inputTokens1m) {
        this.inputTokens1m = inputTokens1m;
    }

    public Long getCachedInputTokens1m() {
        return cachedInputTokens1m;
    }

    public void setCachedInputTokens1m(Long cachedInputTokens1m) {
        this.cachedInputTokens1m = cachedInputTokens1m;
    }

    public Long getOutputTokens1m() {
        return outputTokens1m;
    }

    public void setOutputTokens1m(Long outputTokens1m) {
        this.outputTokens1m = outputTokens1m;
    }

    public BigDecimal getCostUsd1m() {
        return costUsd1m;
    }

    public void setCostUsd1m(BigDecimal costUsd1m) {
        this.costUsd1m = costUsd1m;
    }
}
