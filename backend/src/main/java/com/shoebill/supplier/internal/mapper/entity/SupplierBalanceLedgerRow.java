package com.shoebill.supplier.internal.mapper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class SupplierBalanceLedgerRow {
    private Long id;
    private String settlementKey;
    private String requestId;
    private String attemptId;
    private Long providerId;
    private Long accountId;
    private String balanceScopeCode;
    private String ledgerType;
    private BigDecimal deltaUsd;
    private BigDecimal apiCostUsd;
    private BigDecimal userCostUsd;
    private BigDecimal balanceAfterUsd;
    private BigDecimal overageUsd;
    private Long ledgerSeq;
    private String remark;
    private LocalDateTime createTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getSettlementKey() {
        return settlementKey;
    }

    public void setSettlementKey(String settlementKey) {
        this.settlementKey = settlementKey;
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

    public Long getProviderId() {
        return providerId;
    }

    public void setProviderId(Long providerId) {
        this.providerId = providerId;
    }

    public Long getAccountId() {
        return accountId;
    }

    public void setAccountId(Long accountId) {
        this.accountId = accountId;
    }

    public String getBalanceScopeCode() {
        return balanceScopeCode;
    }

    public void setBalanceScopeCode(String balanceScopeCode) {
        this.balanceScopeCode = balanceScopeCode;
    }

    public String getLedgerType() {
        return ledgerType;
    }

    public void setLedgerType(String ledgerType) {
        this.ledgerType = ledgerType;
    }

    public BigDecimal getDeltaUsd() {
        return deltaUsd;
    }

    public void setDeltaUsd(BigDecimal deltaUsd) {
        this.deltaUsd = deltaUsd;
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

    public BigDecimal getBalanceAfterUsd() {
        return balanceAfterUsd;
    }

    public void setBalanceAfterUsd(BigDecimal balanceAfterUsd) {
        this.balanceAfterUsd = balanceAfterUsd;
    }

    public BigDecimal getOverageUsd() {
        return overageUsd;
    }

    public void setOverageUsd(BigDecimal overageUsd) {
        this.overageUsd = overageUsd;
    }

    public Long getLedgerSeq() {
        return ledgerSeq;
    }

    public void setLedgerSeq(Long ledgerSeq) {
        this.ledgerSeq = ledgerSeq;
    }

    public String getRemark() {
        return remark;
    }

    public void setRemark(String remark) {
        this.remark = remark;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }
}
