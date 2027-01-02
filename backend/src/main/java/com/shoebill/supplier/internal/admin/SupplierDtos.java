package com.shoebill.supplier.internal.admin;

import java.math.BigDecimal;
import java.util.List;

public final class SupplierDtos {
    private SupplierDtos() {}

    public record ProviderKeyDto(
            long id,
            long providerId,
            String accountCode,
            String name,
            String authType,
            String externalIdentity,
            String keyMask,
            String balanceScopeCode,
            int priority,
            int weight,
            Long maxConcurrency,
            String healthStatus,
            String credentialStatus,
            String expiresTime,
            BigDecimal localSpentUsd,
            String status,
            String createTime
    ) {}

    public record ProviderDto(
            long id,
            String providerCode,
            String name,
            String billingMode,
            String authType,
            String upstreamProtocol,
            // 兼容 SUB-001 前端字段
            String supplierType,
            String protocol,
            String baseUrl,
            boolean supportsCancel,
            BigDecimal priceMultiplier,
            String balanceScopeCode,
            BigDecimal balanceUsd,
            BigDecimal overageUsd,
            boolean balancePaused,
            String status,
            List<ProviderKeyDto> keys,
            String createTime
    ) {}

    public record ProviderCreateReq(
            String name,
            String baseUrl,
            Boolean supportsCancel,
            String billingMode,
            String authType,
            String upstreamProtocol,
            // 兼容 SUB-001 字段
            String supplierType,
            String protocol,
            BigDecimal priceMultiplier,
            String balanceScopeCode,
            BigDecimal balanceUsd
    ) {
        public ProviderCreateReq(String name, String baseUrl, Boolean supportsCancel) {
            this(name, baseUrl, supportsCancel, null, null, null, null, null, null, null, null);
        }
    }

    public record ProviderUpdateReq(
            String name,
            String baseUrl,
            Boolean supportsCancel,
            String status,
            String billingMode,
            String authType,
            String upstreamProtocol,
            // 兼容 SUB-001 字段
            String supplierType,
            String protocol,
            BigDecimal priceMultiplier,
            String balanceScopeCode
    ) {
        public ProviderUpdateReq(String name, String baseUrl, Boolean supportsCancel, String status) {
            this(name, baseUrl, supportsCancel, status, null, null, null, null, null, null, null);
        }
    }

    public record ProviderKeyCreateReq(
            String apiKey,
            String name,
            String authType,
            String credentialExpiresTime,
            String balanceScopeCode,
            Integer priority,
            Integer weight,
            Long maxConcurrency
    ) {
        public ProviderKeyCreateReq(String apiKey, String name) {
            this(apiKey, name, null, null, null, null, null, null);
        }

        public ProviderKeyCreateReq(String apiKey) {
            this(apiKey, null, null, null, null, null, null, null);
        }
    }

    public record StatusUpdateReq(
            String status,
            String healthStatus
    ) {
        public StatusUpdateReq(String status) {
            this(status, null);
        }
    }

    public record ModelConfigDto(
            long id,
            String supplierModelCode,
            String modelCode,
            String upstreamModel,
            long providerId,
            String supplierCode,
            String providerName,
            String billingMode,
            String supplierType,
            String upstreamProtocol,
            boolean supportsCancel,
            int priority,
            long totalConcurrency,
            Long totalRpm,
            Long totalTpm,
            long defaultUserConcurrency,
            long maxOutputTokens,
            long maxExecSeconds,
            long maxWaitSeconds,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion,
            BigDecimal priceMultiplier,
            String backoffFactor,
            String status
    ) {}

    public record ModelUpsertReq(
            String modelCode,
            String upstreamModel,
            Long providerId,
            Long totalConcurrency,
            Long totalRpm,
            Long totalTpm,
            Long defaultUserConcurrency,
            Long maxOutputTokens,
            Long maxExecSeconds,
            Long maxWaitSeconds,
            BigDecimal inputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            BigDecimal outputPricePerMillion,
            String status,
            Integer priority
    ) {
        public ModelUpsertReq(
                String modelCode,
                String upstreamModel,
                Long providerId,
                Long totalConcurrency,
                Long totalRpm,
                Long totalTpm,
                Long defaultUserConcurrency,
                Long maxOutputTokens,
                Long maxExecSeconds,
                Long maxWaitSeconds,
                BigDecimal inputPricePerMillion,
                BigDecimal cachedInputPricePerMillion,
                BigDecimal outputPricePerMillion,
                String status
        ) {
            this(modelCode, upstreamModel, providerId, totalConcurrency, totalRpm, totalTpm,
                    defaultUserConcurrency, maxOutputTokens, maxExecSeconds, maxWaitSeconds,
                    inputPricePerMillion, cachedInputPricePerMillion, outputPricePerMillion, status, null);
        }
    }

    public record BalanceAdjustReq(
            String action,
            BigDecimal amountUsd,
            String remark
    ) {}

    public record BalanceViewDto(
            long providerId,
            String providerCode,
            String billingMode,
            String supplierType,
            String balanceScopeCode,
            BigDecimal balanceUsd,
            BigDecimal reservedUsd,
            BigDecimal availableUsd,
            BigDecimal overageUsd,
            boolean paused,
            long seq
    ) {}

    public record BalanceLedgerDto(
            long id,
            String settlementKey,
            String requestId,
            String attemptId,
            long providerId,
            Long accountId,
            String balanceScopeCode,
            String ledgerType,
            BigDecimal deltaUsd,
            BigDecimal apiCostUsd,
            BigDecimal userCostUsd,
            BigDecimal balanceAfterUsd,
            BigDecimal overageUsd,
            long ledgerSeq,
            String remark,
            String createTime
    ) {}

    public record EntitlementWindowDto(
            long id,
            String balanceScopeCode,
            long accountId,
            String resourceCode,
            String windowCode,
            String unit,
            BigDecimal usedValue,
            BigDecimal limitValue,
            BigDecimal usedPercent,
            String resetTime,
            String observedTime,
            String sourceType,
            String status
    ) {}

    public record EntitlementUpsertReq(
            String resourceCode,
            String windowCode,
            String unit,
            BigDecimal usedValue,
            BigDecimal limitValue,
            BigDecimal usedPercent,
            String resetTime,
            String status
    ) {}
}
