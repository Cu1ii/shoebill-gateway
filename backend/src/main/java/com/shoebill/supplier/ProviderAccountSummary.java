package com.shoebill.supplier;

import java.math.BigDecimal;

public record ProviderAccountSummary(
        long accountId,
        String accountCode,
        String accountName,
        long providerId,
        String providerCode,
        String providerName,
        SupplierType supplierType,
        AccountAuthType authType,
        String keyMask,
        String balanceScopeCode,
        AccountHealthStatus healthStatus,
        String status,
        BigDecimal localSpentUsd
) {}
