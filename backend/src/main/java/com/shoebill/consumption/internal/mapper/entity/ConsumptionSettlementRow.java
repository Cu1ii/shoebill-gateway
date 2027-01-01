package com.shoebill.consumption.internal.mapper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class ConsumptionSettlementRow {
    private Long id;
    private String eventId;
    private String requestId;
    private String attemptId;
    private String settlementKey;
    private Long userId;
    private String userCode;
    private Long supplierId;
    private String supplierCode;
    private Long modelId;
    private String modelCode;
    private Long accountId;
    private String accountCode;
    private String supplierType;
    private String userReservationId;
    private String supplierReservationId;
    private BigDecimal inputPricePerMillion;
    private BigDecimal cachedInputPricePerMillion;
    private BigDecimal outputPricePerMillion;
    private BigDecimal priceMultiplier;
    private Long inputTokens;
    private Long cachedInputTokens;
    private Long outputTokens;
    private Integer zeroOutputWaived;
    private BigDecimal apiCostUsd;
    private BigDecimal userCostUsd;
    private BigDecimal overageUsd;
    private Integer feeKnown;
    private String settlementStatus;
    private LocalDateTime quotaWindowStartTime;
    private String reconcileNote;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getEventId() {
        return eventId;
    }

    public void setEventId(String eventId) {
        this.eventId = eventId;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
    }

    public String getAttemptId() {
        return attemptId;
    }

    public void setAttemptId(String attemptId) {
        this.attemptId = attemptId;
    }

    public String getSettlementKey() {
        return settlementKey;
    }

    public void setSettlementKey(String settlementKey) {
        this.settlementKey = settlementKey;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
    }

    public String getUserCode() {
        return userCode;
    }

    public void setUserCode(String userCode) {
        this.userCode = userCode;
    }

    public Long getSupplierId() {
        return supplierId;
    }

    public void setSupplierId(Long supplierId) {
        this.supplierId = supplierId;
    }

    public String getSupplierCode() {
        return supplierCode;
    }

    public void setSupplierCode(String supplierCode) {
        this.supplierCode = supplierCode;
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

    public Long getAccountId() {
        return accountId;
    }

    public void setAccountId(Long accountId) {
        this.accountId = accountId;
    }

    public String getAccountCode() {
        return accountCode;
    }

    public void setAccountCode(String accountCode) {
        this.accountCode = accountCode;
    }

    public String getSupplierType() {
        return supplierType;
    }

    public void setSupplierType(String supplierType) {
        this.supplierType = supplierType;
    }

    public String getUserReservationId() {
        return userReservationId;
    }

    public void setUserReservationId(String userReservationId) {
        this.userReservationId = userReservationId;
    }

    public String getSupplierReservationId() {
        return supplierReservationId;
    }

    public void setSupplierReservationId(String supplierReservationId) {
        this.supplierReservationId = supplierReservationId;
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

    public BigDecimal getPriceMultiplier() {
        return priceMultiplier;
    }

    public void setPriceMultiplier(BigDecimal priceMultiplier) {
        this.priceMultiplier = priceMultiplier;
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

    public Integer getZeroOutputWaived() {
        return zeroOutputWaived;
    }

    public void setZeroOutputWaived(Integer zeroOutputWaived) {
        this.zeroOutputWaived = zeroOutputWaived;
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

    public BigDecimal getOverageUsd() {
        return overageUsd;
    }

    public void setOverageUsd(BigDecimal overageUsd) {
        this.overageUsd = overageUsd;
    }

    public Integer getFeeKnown() {
        return feeKnown;
    }

    public void setFeeKnown(Integer feeKnown) {
        this.feeKnown = feeKnown;
    }

    public String getSettlementStatus() {
        return settlementStatus;
    }

    public void setSettlementStatus(String settlementStatus) {
        this.settlementStatus = settlementStatus;
    }

    public LocalDateTime getQuotaWindowStartTime() {
        return quotaWindowStartTime;
    }

    public void setQuotaWindowStartTime(LocalDateTime quotaWindowStartTime) {
        this.quotaWindowStartTime = quotaWindowStartTime;
    }

    public String getReconcileNote() {
        return reconcileNote;
    }

    public void setReconcileNote(String reconcileNote) {
        this.reconcileNote = reconcileNote;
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
