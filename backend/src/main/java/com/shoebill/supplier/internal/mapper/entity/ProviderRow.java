package com.shoebill.supplier.internal.mapper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class ProviderRow {
    private Long id;
    private String providerCode;
    private String name;
    private String billingMode;
    private String authType;
    private String upstreamProtocol;
    private String baseUrl;
    private Integer supportsCancel;
    private BigDecimal priceMultiplier;
    private String balanceScopeCode;
    private BigDecimal balanceUsd;
    private BigDecimal overageUsd;
    private Long balanceSeq;
    private Integer balancePaused;
    private String status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getProviderCode() {
        return providerCode;
    }

    public void setProviderCode(String providerCode) {
        this.providerCode = providerCode;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getBillingMode() {
        return billingMode;
    }

    public void setBillingMode(String billingMode) {
        this.billingMode = billingMode;
    }

    public String getAuthType() {
        return authType;
    }

    public void setAuthType(String authType) {
        this.authType = authType;
    }

    public String getUpstreamProtocol() {
        return upstreamProtocol;
    }

    public void setUpstreamProtocol(String upstreamProtocol) {
        this.upstreamProtocol = upstreamProtocol;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public Integer getSupportsCancel() {
        return supportsCancel;
    }

    public void setSupportsCancel(Integer supportsCancel) {
        this.supportsCancel = supportsCancel;
    }

    public BigDecimal getPriceMultiplier() {
        return priceMultiplier;
    }

    public void setPriceMultiplier(BigDecimal priceMultiplier) {
        this.priceMultiplier = priceMultiplier;
    }

    public String getBalanceScopeCode() {
        return balanceScopeCode;
    }

    public void setBalanceScopeCode(String balanceScopeCode) {
        this.balanceScopeCode = balanceScopeCode;
    }

    public BigDecimal getBalanceUsd() {
        return balanceUsd;
    }

    public void setBalanceUsd(BigDecimal balanceUsd) {
        this.balanceUsd = balanceUsd;
    }

    public BigDecimal getOverageUsd() {
        return overageUsd;
    }

    public void setOverageUsd(BigDecimal overageUsd) {
        this.overageUsd = overageUsd;
    }

    public Long getBalanceSeq() {
        return balanceSeq;
    }

    public void setBalanceSeq(Long balanceSeq) {
        this.balanceSeq = balanceSeq;
    }

    public Integer getBalancePaused() {
        return balancePaused;
    }

    public void setBalancePaused(Integer balancePaused) {
        this.balancePaused = balancePaused;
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
