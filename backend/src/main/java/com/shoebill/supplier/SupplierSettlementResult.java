package com.shoebill.supplier;

import java.math.BigDecimal;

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
