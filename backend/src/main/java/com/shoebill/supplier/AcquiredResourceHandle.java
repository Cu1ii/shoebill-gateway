package com.shoebill.supplier;

import java.math.BigDecimal;

public record AcquiredResourceHandle(
        boolean acquired,
        String failureReason,
        String reservationId,
        long supplierId,
        String supplierCode,
        SupplierType supplierType,
        long modelId,
        String modelCode,
        long accountId,
        String accountCode,
        String accountName,
        String balanceScopeCode,
        boolean supportsCancel,
        BigDecimal estimatedApiCostUsd,
        BigDecimal estimatedUserCostUsd
) {
    public static AcquiredResourceHandle failed(String reason, long supplierId, long accountId, String accountCode) {
        return new AcquiredResourceHandle(
                false, reason, null, supplierId, "", SupplierType.API_KEY,
                0L, "", accountId, accountCode, "", "", true,
                BigDecimal.ZERO, BigDecimal.ZERO
        );
    }
}
