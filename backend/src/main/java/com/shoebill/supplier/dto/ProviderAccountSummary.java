package com.shoebill.supplier.dto;

import java.math.BigDecimal;

/**
 * 供应商账号对外摘要视图，供目录查询与管理展示使用（不暴露明文密钥，仅含 {@code keyMask}）。
 *
 * @param balanceScopeCode 余额共享/隔离作用域编码
 * @param healthStatus 账号健康与可调度状态
 * @param status 账号配置层面的启用状态
 * @param localSpentUsd 本地累计已消费金额（美元）
 */
public record ProviderAccountSummary(
        long accountId,
        String accountCode,
        String accountName,
        long providerId,
        String providerCode,
        String providerName,
        BillingMode billingMode,
        AuthType authType,
        String keyMask,
        String balanceScopeCode,
        AccountHealthStatus healthStatus,
        String status,
        BigDecimal localSpentUsd
) {}
