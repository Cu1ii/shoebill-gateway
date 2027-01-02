package com.shoebill.supplier.dto;

import java.math.BigDecimal;

/**
 * 供应商结算指令。
 * <p>以 settlementKey 作为幂等结算键，关联请求/尝试、账号及余额作用域，并可绑定预占 reservationId；
 * 按 billingMode 区分 API 余额实扣或订阅用量记账，携带 API 成本、用户成本与输入/缓存输入/输出 Token 用量。</p>
 */
public record SupplierSettlementCommand(
        String settlementKey,
        String requestId,
        String attemptId,
        long supplierId,
        String supplierCode,
        long accountId,
        String accountCode,
        String balanceScopeCode,
        BillingMode billingMode,
        String reservationId,
        BigDecimal apiCostUsd,
        BigDecimal userCostUsd,
        long inputTokens,
        long cachedInputTokens,
        long outputTokens
) {}
