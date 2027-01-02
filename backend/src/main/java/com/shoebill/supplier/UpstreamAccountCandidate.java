package com.shoebill.supplier;

public record UpstreamAccountCandidate(
        long accountId,
        String accountCode,
        String accountName,
        long providerId,
        String supplierCode,
        BillingMode billingMode,
        AuthType authType,
        UpstreamProtocol upstreamProtocol,
        String balanceScopeCode,
        int priority,
        int weight,
        Long maxConcurrency,
        AccountHealthStatus healthStatus,
        long activeConcurrency
) {}
