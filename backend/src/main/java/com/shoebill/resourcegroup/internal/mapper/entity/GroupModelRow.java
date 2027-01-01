package com.shoebill.resourcegroup.internal.mapper.entity;

import java.time.LocalDateTime;

public class GroupModelRow {

    private Long id;
    private Long groupId;
    private Long modelId;
    private Integer capacityPercent;
    private Long userConcurrencyLimit;
    private Long userQueueLimit;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Long getGroupId() {
        return groupId;
    }

    public void setGroupId(Long groupId) {
        this.groupId = groupId;
    }

    public Long getModelId() {
        return modelId;
    }

    public void setModelId(Long modelId) {
        this.modelId = modelId;
    }

    public Integer getCapacityPercent() {
        return capacityPercent;
    }

    public void setCapacityPercent(Integer capacityPercent) {
        this.capacityPercent = capacityPercent;
    }

    public Long getUserConcurrencyLimit() {
        return userConcurrencyLimit;
    }

    public void setUserConcurrencyLimit(Long userConcurrencyLimit) {
        this.userConcurrencyLimit = userConcurrencyLimit;
    }

    public Long getUserQueueLimit() {
        return userQueueLimit;
    }

    public void setUserQueueLimit(Long userQueueLimit) {
        this.userQueueLimit = userQueueLimit;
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
