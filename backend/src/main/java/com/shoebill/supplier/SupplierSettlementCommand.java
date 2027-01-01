package com.shoebill.supplier;

import java.math.BigDecimal;

public record SupplierSettlementCommand(
        String settlementKey,
        String requestId,
        String attemptId,
        long supplierId,
        String supplierCode,
        long accountId,
        String accountCode,
        String balanceScopeCode,
        SupplierType supplierType,
        String reservationId,
        BigDecimal apiCostUsd,
        BigDecimal userCostUsd,
        long inputTokens,
        long cachedInputTokens,
        long outputTokens
) {}
