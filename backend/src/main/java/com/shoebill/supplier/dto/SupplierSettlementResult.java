package com.shoebill.supplier.dto;

import java.math.BigDecimal;

/**
 * 供应商结算结果。
 * <p>返回结算状态（如 SETTLED、OVERAGE_RECORDED、SUBSCRIPTION_RECORDED）、余额变动 deltaUsd、结算后余额、
 * 超额金额 overageUsd、是否触发暂停、账本序列号 ledgerSeq，以及是否命中幂等重放 idempotentReplay。</p>
 */
public record SupplierSettlementResult(
        String status,
        String settlementKey,
        BigDecimal deltaUsd,
        BigDecimal balanceAfterUsd,
        BigDecimal overageUsd,
        boolean paused,
        long ledgerSeq,
        boolean idempotentReplay
) {}
