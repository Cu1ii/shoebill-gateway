package com.shoebill.supplier.internal.mapper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class UpstreamEntitlementWindowRow {
    private Long id;
    private String balanceScopeCode;
    private Long accountId;
    private String resourceCode;
    private String windowCode;
    private String unit;
    private BigDecimal usedValue;
    private BigDecimal limitValue;
    private BigDecimal usedPercent;
    private LocalDateTime resetTime;
    private LocalDateTime observedTime;
    private String sourceType;
    private String status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getBalanceScopeCode() {
        return balanceScopeCode;
    }

    public void setBalanceScopeCode(String balanceScopeCode) {
        this.balanceScopeCode = balanceScopeCode;
    }

    public Long getAccountId() {
        return accountId;
    }

    public void setAccountId(Long accountId) {
        this.accountId = accountId;
    }

    public String getResourceCode() {
        return resourceCode;
    }

    public void setResourceCode(String resourceCode) {
        this.resourceCode = resourceCode;
    }

    public String getWindowCode() {
        return windowCode;
    }

    public void setWindowCode(String windowCode) {
        this.windowCode = windowCode;
    }

    public String getUnit() {
        return unit;
    }

    public void setUnit(String unit) {
        this.unit = unit;
    }

    public BigDecimal getUsedValue() {
        return usedValue;
    }

    public void setUsedValue(BigDecimal usedValue) {
        this.usedValue = usedValue;
    }

    public BigDecimal getLimitValue() {
        return limitValue;
    }

    public void setLimitValue(BigDecimal limitValue) {
        this.limitValue = limitValue;
    }

    public BigDecimal getUsedPercent() {
        return usedPercent;
    }

    public void setUsedPercent(BigDecimal usedPercent) {
        this.usedPercent = usedPercent;
    }

    public LocalDateTime getResetTime() {
        return resetTime;
    }

    public void setResetTime(LocalDateTime resetTime) {
        this.resetTime = resetTime;
    }

    public LocalDateTime getObservedTime() {
        return observedTime;
    }

    public void setObservedTime(LocalDateTime observedTime) {
        this.observedTime = observedTime;
    }

    public String getSourceType() {
        return sourceType;
    }

    public void setSourceType(String sourceType) {
        this.sourceType = sourceType;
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
