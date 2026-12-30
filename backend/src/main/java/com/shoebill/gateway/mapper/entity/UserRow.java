package com.shoebill.gateway.mapper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class UserRow {
    private Long id;
    private String name;
    private Long groupId;
    private String status;
    private BigDecimal quotaLimit;
    private String quotaPeriod;
    private LocalDateTime quotaWindowStartTime;
    private BigDecimal quotaUsed;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Long getGroupId() {
        return groupId;
    }

    public void setGroupId(Long groupId) {
        this.groupId = groupId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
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
