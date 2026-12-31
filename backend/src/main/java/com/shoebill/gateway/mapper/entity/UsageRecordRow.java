package com.shoebill.gateway.mapper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class UsageRecordRow {
    private Long id;
    private String requestId;
    private Long apiKeyId;
    private Long userId;
    private Long groupId;
    private Long providerId;
    private Long providerKeyId;
    private String providerKeyName;
    private Long modelId;
    private String modelCode;
    private String reasoningEffort;
    private LocalDateTime createTime;
    private LocalDateTime finishTime;
    private String disposition;
    private String rejectReason;
    private String triggerCondition;
    private Long queueWaitMs;
    private Long execDurationMs;
    private Long inputTokens;
    private Long cachedInputTokens;
    private Long outputTokens;
    private BigDecimal costUsd;
    private Integer upstreamStopped;
    private Integer isSuccess;
    private String instanceId;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getRequestId() {
        return requestId;
    }

    public void setRequestId(String requestId) {
        this.requestId = requestId;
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

    public String getReasoningEffort() {
        return reasoningEffort;
    }

    public void setReasoningEffort(String reasoningEffort) {
        this.reasoningEffort = reasoningEffort;
    }

    public LocalDateTime getCreateTime() {
        return createTime;
    }

    public void setCreateTime(LocalDateTime createTime) {
        this.createTime = createTime;
    }

    public LocalDateTime getFinishTime() {
        return finishTime;
    }

    public void setFinishTime(LocalDateTime finishTime) {
        this.finishTime = finishTime;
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

    public Long getQueueWaitMs() {
        return queueWaitMs;
    }

    public void setQueueWaitMs(Long queueWaitMs) {
        this.queueWaitMs = queueWaitMs;
    }

    public Long getExecDurationMs() {
        return execDurationMs;
    }

    public void setExecDurationMs(Long execDurationMs) {
        this.execDurationMs = execDurationMs;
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

    public BigDecimal getCostUsd() {
        return costUsd;
    }

    public void setCostUsd(BigDecimal costUsd) {
        this.costUsd = costUsd;
    }

    public Integer getUpstreamStopped() {
        return upstreamStopped;
    }

    public void setUpstreamStopped(Integer upstreamStopped) {
        this.upstreamStopped = upstreamStopped;
    }

    public Integer getIsSuccess() {
        return isSuccess;
    }

    public void setIsSuccess(Integer isSuccess) {
        this.isSuccess = isSuccess;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId;
    }
}
