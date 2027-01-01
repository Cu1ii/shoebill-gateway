package com.shoebill.resourcegroup;

import java.math.BigDecimal;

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
