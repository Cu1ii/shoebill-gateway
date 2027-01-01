package com.shoebill.supplier.internal.mapper.entity;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public class ProviderKeyRow {
    private Long id;
    private String accountCode;
    private Long providerId;
    private String name;
    private String authType;
    private String apiKey;
    private LocalDateTime credentialExpiresTime;
    private String balanceScopeCode;
    private Integer priority;
    private Integer weight;
    private Long maxConcurrency;
    private String healthStatus;
    private LocalDateTime cooldownUntilTime;
    private Integer consecutiveFailures;
    private BigDecimal localSpentUsd;
    private String status;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;

    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public String getAccountCode() {
        return accountCode;
    }

    public void setAccountCode(String accountCode) {
        this.accountCode = accountCode;
    }

    public Long getProviderId() {
        return providerId;
    }

    public void setProviderId(Long providerId) {
        this.providerId = providerId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getAuthType() {
        return authType;
    }

    public void setAuthType(String authType) {
        this.authType = authType;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public LocalDateTime getCredentialExpiresTime() {
        return credentialExpiresTime;
    }

    public void setCredentialExpiresTime(LocalDateTime credentialExpiresTime) {
        this.credentialExpiresTime = credentialExpiresTime;
    }

    public String getBalanceScopeCode() {
        return balanceScopeCode;
    }

    public void setBalanceScopeCode(String balanceScopeCode) {
        this.balanceScopeCode = balanceScopeCode;
    }

    public Integer getPriority() {
        return priority;
    }

    public void setPriority(Integer priority) {
        this.priority = priority;
    }

    public Integer getWeight() {
        return weight;
    }

    public void setWeight(Integer weight) {
        this.weight = weight;
    }

    public Long getMaxConcurrency() {
        return maxConcurrency;
    }

    public void setMaxConcurrency(Long maxConcurrency) {
        this.maxConcurrency = maxConcurrency;
    }

    public String getHealthStatus() {
        return healthStatus;
    }

    public void setHealthStatus(String healthStatus) {
        this.healthStatus = healthStatus;
    }

    public LocalDateTime getCooldownUntilTime() {
        return cooldownUntilTime;
    }

    public void setCooldownUntilTime(LocalDateTime cooldownUntilTime) {
        this.cooldownUntilTime = cooldownUntilTime;
    }

    public Integer getConsecutiveFailures() {
        return consecutiveFailures;
    }

    public void setConsecutiveFailures(Integer consecutiveFailures) {
        this.consecutiveFailures = consecutiveFailures;
    }

    public BigDecimal getLocalSpentUsd() {
        return localSpentUsd;
    }

    public void setLocalSpentUsd(BigDecimal localSpentUsd) {
        this.localSpentUsd = localSpentUsd;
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
