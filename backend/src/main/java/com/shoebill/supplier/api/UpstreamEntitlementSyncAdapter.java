package com.shoebill.supplier.api;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订阅供应商外部权益同步扩展接口（按厂商协议可拔插）。
 */
public interface UpstreamEntitlementSyncAdapter {

    String supportedProtocol();

    List<EntitlementObservation> fetchEntitlements(
            String supplierCode,
            String accountCode,
            String baseUrl,
            String credentialToken
    );

    record EntitlementObservation(
            String resourceCode,
            String windowCode,
            String unit,
            BigDecimal usedValue,
            BigDecimal limitValue,
            BigDecimal usedPercent,
            LocalDateTime resetTime,
            String sourceType,
            String status
    ) {}
}
