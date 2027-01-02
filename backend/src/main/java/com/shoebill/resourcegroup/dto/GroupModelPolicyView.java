package com.shoebill.resourcegroup.dto;

import java.math.BigDecimal;

/**
 * 用户组-模型策略视图：包含容量百分比、单用户并发/排队上限，以及按百分比折算的组级并发、RPM、TPM。
 */
public record GroupModelPolicyView(
        long id,
        long groupId,
        String groupCode,
        String groupName,
        long modelId,
        String modelCode,
        BigDecimal capacityPercent,
        long userConcurrencyLimit,
        long userQueueLimit,
        long groupConcurrency,
        long groupRpm,
        long groupTpm
) {}
