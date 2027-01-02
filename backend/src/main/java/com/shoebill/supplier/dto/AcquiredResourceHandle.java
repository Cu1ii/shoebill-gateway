package com.shoebill.supplier.dto;

import java.math.BigDecimal;

/**
 * 上游资源获取结果句柄，贯穿单次调用的并发占用、余额预留与结算/释放流程。
 * <p>
 * 当 {@code acquired} 为 {@code true} 时携带有效的 {@code reservationId} 及预估成本；
 * 为 {@code false} 时表示获取失败，{@code failureReason} 记录失败原因（可通过 {@link #failed} 构造）。
 *
 * @param supportsCancel 上游是否支持取消调用
 * @param estimatedApiCostUsd 预估上游 API 成本（美元）
 * @param estimatedUserCostUsd 预估用户侧计费成本（美元）
 */
public record AcquiredResourceHandle(
        boolean acquired,
        String failureReason,
        String reservationId,
        long supplierId,
        String supplierCode,
        BillingMode billingMode,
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
                false, reason, null, supplierId, "", BillingMode.PAY_AS_YOU_GO,
                0L, "", accountId, accountCode, "", "", true,
                BigDecimal.ZERO, BigDecimal.ZERO
        );
    }
}
