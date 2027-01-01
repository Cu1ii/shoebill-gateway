package com.shoebill.consumption.internal.mapper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class UserQuotaRow {
    private Long id;
    private Long userId;
    private String userCode;
    private BigDecimal quotaLimit;
    private String quotaPeriod;
    private LocalDateTime quotaWindowStartTime;
    private BigDecimal quotaUsed;
    private BigDecimal quotaReserved;
    private BigDecimal overageUsd;
    private Integer pausedForOverage;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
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

    public BigDecimal getQuotaLimit() {
        return quotaLimit;
    }

    public void setQuotaLimit(BigDecimal quotaLimit) {
        this.quotaLimit = quotaLimit;
    }

    public String getQuotaPeriod() {
        return quotaPeriod;
    }

    public void setQuotaPeriod(String quotaPeriod) {
        this.quotaPeriod = quotaPeriod;
    }

    public LocalDateTime getQuotaWindowStartTime() {
        return quotaWindowStartTime;
    }

    public void setQuotaWindowStartTime(LocalDateTime quotaWindowStartTime) {
        this.quotaWindowStartTime = quotaWindowStartTime;
    }

    public BigDecimal getQuotaUsed() {
        return quotaUsed;
    }

    public void setQuotaUsed(BigDecimal quotaUsed) {
        this.quotaUsed = quotaUsed;
    }

    public BigDecimal getQuotaReserved() {
        return quotaReserved;
    }

    public void setQuotaReserved(BigDecimal quotaReserved) {
        this.quotaReserved = quotaReserved;
    }

    public BigDecimal getOverageUsd() {
        return overageUsd;
    }

    public void setOverageUsd(BigDecimal overageUsd) {
        this.overageUsd = overageUsd;
    }

    public Integer getPausedForOverage() {
        return pausedForOverage;
    }

    public void setPausedForOverage(Integer pausedForOverage) {
        this.pausedForOverage = pausedForOverage;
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
