package com.shoebill.supplier;

import java.math.BigDecimal;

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
