package com.shoebill.supplier;

import java.math.BigDecimal;

public record SupplierModelView(
        long id,
        String supplierModelCode,
        String modelCode,
        long providerId,
        String supplierCode,
        String supplierName,
        BillingMode billingMode,
        AuthType authType,
        UpstreamProtocol upstreamProtocol,
        String upstreamModel,
        boolean supportsCancel,
        int priority,
        long totalConcurrency,
        Long totalRpm,
        Long totalTpm,
        long maxOutputTokens,
        long maxExecSeconds,
        long defaultUserConcurrency,
        long maxWaitSeconds,
        BigDecimal inputPricePerMillion,
        BigDecimal cachedInputPricePerMillion,
        BigDecimal outputPricePerMillion,
        BigDecimal priceMultiplier,
        String status
) {}
