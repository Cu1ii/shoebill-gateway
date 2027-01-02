package com.shoebill.supplier.dto;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;

/**
 * 单次上游调用请求契约（不含客户端连接、网关 Key、厂商凭证或数据库自增主键）。
 */
public record SupplierRequest(
        String requestId,
        String attemptId,
        String supplierCode,
        String modelCode,
        String accountCode,
        String reservationId,
        Instant deadline,
        String sessionAffinityKey,
        ClientProtocol requestProtocol,
        JsonNode body,
        boolean stream
) {}
