package com.shoebill.inference.internal.entity;

import java.time.LocalDateTime;

public class InferenceRequestRow {

    private Long id;
    private String requestId;
    private String requestedModel;
    private String schedulingScope;
    private Long userId;
    private String userCode;
    private Long apiKeyId;
    private String apiKeyCode;
    private Long groupId;
    private String groupCode;
    private String disposition;
    private String rejectReason;
    private String triggerCondition;
    private Integer httpStatus;
    private String errorCode;
    private String reasoningEffort;
    private Long queueWaitMs;
    private Long execDurationMs;
    private Integer attemptCount;
    private Integer firstTokenReceived;
    private String finalSupplierCode;
    private String finalModelCode;
    private String finalAccountCode;
    private Long inputTokens;
    private Long cachedInputTokens;
    private Long outputTokens;
    private Integer upstreamStopped;
    private String instanceId;
    private LocalDateTime createTime;
    private LocalDateTime finishTime;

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

    public String getRequestedModel() {
        return requestedModel;
    }

    public void setRequestedModel(String requestedModel) {
        this.requestedModel = requestedModel;
    }

    public String getSchedulingScope() {
        return schedulingScope;
    }

    public void setSchedulingScope(String schedulingScope) {
        this.schedulingScope = schedulingScope;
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

    public Long getApiKeyId() {
        return apiKeyId;
    }

    public void setApiKeyId(Long apiKeyId) {
        this.apiKeyId = apiKeyId;
    }

    public String getApiKeyCode() {
        return apiKeyCode;
    }

    public void setApiKeyCode(String apiKeyCode) {
        this.apiKeyCode = apiKeyCode;
    }

    public Long getGroupId() {
        return groupId;
    }

    public void setGroupId(Long groupId) {
        this.groupId = groupId;
    }

    public String getGroupCode() {
        return groupCode;
    }

    public void setGroupCode(String groupCode) {
        this.groupCode = groupCode;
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

    public Integer getHttpStatus() {
        return httpStatus;
    }

    public void setHttpStatus(Integer httpStatus) {
        this.httpStatus = httpStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public void setErrorCode(String errorCode) {
        this.errorCode = errorCode;
    }

    public String getReasoningEffort() {
        return reasoningEffort;
    }

    public void setReasoningEffort(String reasoningEffort) {
        this.reasoningEffort = reasoningEffort;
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

    public Integer getAttemptCount() {
        return attemptCount;
    }

    public void setAttemptCount(Integer attemptCount) {
        this.attemptCount = attemptCount;
    }

    public Integer getFirstTokenReceived() {
        return firstTokenReceived;
    }

    public void setFirstTokenReceived(Integer firstTokenReceived) {
        this.firstTokenReceived = firstTokenReceived;
    }

    public String getFinalSupplierCode() {
        return finalSupplierCode;
    }

    public void setFinalSupplierCode(String finalSupplierCode) {
        this.finalSupplierCode = finalSupplierCode;
    }

    public String getFinalModelCode() {
        return finalModelCode;
    }

    public void setFinalModelCode(String finalModelCode) {
        this.finalModelCode = finalModelCode;
    }

    public String getFinalAccountCode() {
        return finalAccountCode;
    }

    public void setFinalAccountCode(String finalAccountCode) {
        this.finalAccountCode = finalAccountCode;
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

    public Integer getUpstreamStopped() {
        return upstreamStopped;
    }

    public void setUpstreamStopped(Integer upstreamStopped) {
        this.upstreamStopped = upstreamStopped;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId;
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
}
