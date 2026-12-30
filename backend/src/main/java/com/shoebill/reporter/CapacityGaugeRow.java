package com.shoebill.reporter;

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
