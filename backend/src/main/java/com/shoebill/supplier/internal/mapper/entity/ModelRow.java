package com.shoebill.supplier.internal.mapper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class ModelRow {
    private Long id;
    private String supplierModelCode;
    private String modelCode;
    private Long providerId;
    private String upstreamModel;
    private Integer priority;
    private Long totalConcurrency;
    private Long totalRpm;
    private Long totalTpm;
    private Long maxOutputTokens;
    private Long maxExecSeconds;
    private Long defaultUserConcurrency;
    private Long maxWaitSeconds;
    private BigDecimal inputPricePerMillion;
    private BigDecimal cachedInputPricePerMillion;
    private BigDecimal outputPricePerMillion;
    private String status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getSupplierModelCode() {
        return supplierModelCode;
    }

    public void setSupplierModelCode(String supplierModelCode) {
        this.supplierModelCode = supplierModelCode;
    }

    public String getModelCode() {
        return modelCode;
    }

    public void setModelCode(String modelCode) {
        this.modelCode = modelCode;
    }

    public Long getProviderId() {
        return providerId;
    }

    public void setProviderId(Long providerId) {
        this.providerId = providerId;
    }

    public String getUpstreamModel() {
        return upstreamModel;
    }

    public void setUpstreamModel(String upstreamModel) {
        this.upstreamModel = upstreamModel;
    }

    public Integer getPriority() {
        return priority;
    }

    public void setPriority(Integer priority) {
        this.priority = priority;
    }

    public Long getTotalConcurrency() {
        return totalConcurrency;
    }

    public void setTotalConcurrency(Long totalConcurrency) {
        this.totalConcurrency = totalConcurrency;
    }

    public Long getTotalRpm() {
        return totalRpm;
    }

    public void setTotalRpm(Long totalRpm) {
        this.totalRpm = totalRpm;
    }

    public Long getTotalTpm() {
        return totalTpm;
    }

    public void setTotalTpm(Long totalTpm) {
        this.totalTpm = totalTpm;
    }

    public Long getMaxOutputTokens() {
        return maxOutputTokens;
    }

    public void setMaxOutputTokens(Long maxOutputTokens) {
        this.maxOutputTokens = maxOutputTokens;
    }

    public Long getMaxExecSeconds() {
        return maxExecSeconds;
    }

    public void setMaxExecSeconds(Long maxExecSeconds) {
        this.maxExecSeconds = maxExecSeconds;
    }

    public Long getDefaultUserConcurrency() {
        return defaultUserConcurrency;
    }

    public void setDefaultUserConcurrency(Long defaultUserConcurrency) {
        this.defaultUserConcurrency = defaultUserConcurrency;
    }

    public Long getMaxWaitSeconds() {
        return maxWaitSeconds;
    }

    public void setMaxWaitSeconds(Long maxWaitSeconds) {
        this.maxWaitSeconds = maxWaitSeconds;
    }

    public BigDecimal getInputPricePerMillion() {
        return inputPricePerMillion;
    }

    public void setInputPricePerMillion(BigDecimal inputPricePerMillion) {
        this.inputPricePerMillion = inputPricePerMillion;
    }

    public BigDecimal getCachedInputPricePerMillion() {
        return cachedInputPricePerMillion;
    }

    public void setCachedInputPricePerMillion(BigDecimal cachedInputPricePerMillion) {
        this.cachedInputPricePerMillion = cachedInputPricePerMillion;
    }

    public BigDecimal getOutputPricePerMillion() {
        return outputPricePerMillion;
    }

    public void setOutputPricePerMillion(BigDecimal outputPricePerMillion) {
        this.outputPricePerMillion = outputPricePerMillion;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getUpdateTime() {
        return updateTime;
    }

    public void setUpdateTime(LocalDateTime updateTime) {
        this.updateTime = updateTime;
    }
}
