package com.shoebill.supplier.dto;

/**
 * 上游账号路由候选。
 * <p>描述可用于承接请求的供应商账号及其计费模式、鉴权类型、上游协议、余额作用域、优先级 priority、
 * 权重 weight、最大并发上限、健康状态与当前活跃并发数，供路由层进行账号筛选与负载均衡。</p>
 */
public record UpstreamAccountCandidate(
        long accountId,
        String accountCode,
        String accountName,
        long providerId,
        String supplierCode,
        BillingMode billingMode,
        AuthType authType,
        UpstreamProtocol upstreamProtocol,
        String balanceScopeCode,
        int priority,
        int weight,
        Long maxConcurrency,
        AccountHealthStatus healthStatus,
        long activeConcurrency
) {}
