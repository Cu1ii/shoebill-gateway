package com.shoebill.reporter.dto;

/**
 * 容量水位指标行，汇总指定模型与分组在实例粒度上的配置并发、可用并发、活跃并发及排队请求数。
 */
public record CapacityGaugeRow(
        String modelCode,
        String groupName,
        String instanceId,
        long modelConfiguredConc,
        long modelAvailableConc,
        long modelActiveConc,
        long groupConfiguredConc,
        long groupAvailableConc,
        long groupActiveConc,
        long instanceQueuedRequests
) {
}
