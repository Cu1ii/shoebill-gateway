package com.shoebill.supplier.dto;

import java.math.BigDecimal;

/**
 * 供应商模型计价快照。
 * <p>封装指定供应商与模型的计费模式、每百万 Token 的输入/缓存输入/输出单价及价格倍率，用于上游成本与用户费用核算。</p>
 */
public record SupplierPricing(
        long supplierId,
        String supplierCode,
        long modelId,
        String modelCode,
        BillingMode billingMode,
        BigDecimal inputPricePerMillion,
        BigDecimal cachedInputPricePerMillion,
        BigDecimal outputPricePerMillion,
        BigDecimal priceMultiplier
) {}
