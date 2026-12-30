package com.shoebill.gateway.mapper.entity;

import java.time.LocalDateTime;
import java.util.List;

public class UsageRecordQuery {
    private LocalDateTime startTime;
    private LocalDateTime endTime;
    private Long apiKeyId;
    private Long userId;
    private Long groupId;
    private Long modelId;
    private String disposition;
    private String rejectReason;
    private String triggerCondition;
    private String reasoningEffort;
    private String search;
    private List<Long> matchedUserIds;
    private List<Long> matchedApiKeyIds;
    private int offset;
    private int pageSize;

    public LocalDateTime getStartTime() {
        return startTime;
    }

    public void setStartTime(LocalDateTime startTime) {
        this.startTime = startTime;
    }

    public LocalDateTime getEndTime() {
        return endTime;
    }

    public void setEndTime(LocalDateTime endTime) {
        this.endTime = endTime;
    }

    public Long getApiKeyId() {
        return apiKeyId;
    }

    public void setApiKeyId(Long apiKeyId) {
        this.apiKeyId = apiKeyId;
    }

    public Long getUserId() {
        return userId;
    }

    public void setUserId(Long userId) {
        this.userId = userId;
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

    public String getDisposition() {
        return disposition;
    }

    public void setDisposition(String disposition) {
        this.disposition = disposition;
    }

    public String getRejectReason() {
        return rejectReason;
    }

    public void setRejectReason(String rejectReason) {
        this.rejectReason = rejectReason;
    }

    public String getTriggerCondition() {
        return triggerCondition;
    }

    public void setTriggerCondition(String triggerCondition) {
        this.triggerCondition = triggerCondition;
    }

    public String getReasoningEffort() {
        return reasoningEffort;
    }

    public void setReasoningEffort(String reasoningEffort) {
        this.reasoningEffort = reasoningEffort;
    }

    public String getSearch() {
        return search;
    }

    public void setSearch(String search) {
        this.search = search;
    }

    public List<Long> getMatchedUserIds() {
        return matchedUserIds;
    }

    public void setMatchedUserIds(List<Long> matchedUserIds) {
        this.matchedUserIds = matchedUserIds;
    }

    public List<Long> getMatchedApiKeyIds() {
        return matchedApiKeyIds;
    }

    public void setMatchedApiKeyIds(List<Long> matchedApiKeyIds) {
        this.matchedApiKeyIds = matchedApiKeyIds;
    }

    public int getOffset() {
        return offset;
    }

    public void setOffset(int offset) {
        this.offset = offset;
    }

    public int getPageSize() {
        return pageSize;
    }

    public void setPageSize(int pageSize) {
        this.pageSize = pageSize;
    }
}
