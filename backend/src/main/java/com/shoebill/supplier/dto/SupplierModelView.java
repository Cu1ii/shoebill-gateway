package com.shoebill.supplier.dto;

import java.math.BigDecimal;

/**
 * 供应商模型目录视图。
 * <p>聚合模型与供应商映射、计费模式、鉴权类型、上游协议与上游模型名、并发/RPM/TPM/执行超时限制、
 * 输入/缓存/输出单价与价格倍率以及启停状态，供模型路由筛选与调用计价使用。</p>
 */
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
