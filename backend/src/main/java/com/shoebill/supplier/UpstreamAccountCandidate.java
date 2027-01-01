package com.shoebill.supplier;

public record UpstreamAccountCandidate(
        long accountId,
        String accountCode,
        String accountName,
        long providerId,
        String supplierCode,
        SupplierType supplierType,
        AccountAuthType authType,
        String balanceScopeCode,
        int priority,
        int weight,
        Long maxConcurrency,
        AccountHealthStatus healthStatus,
        long activeConcurrency
) {}
