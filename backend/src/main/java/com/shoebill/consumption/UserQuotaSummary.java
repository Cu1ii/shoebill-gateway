package com.shoebill.consumption;

import java.math.BigDecimal;

public record UserQuotaSummary(
        long userId,
        String userCode,
        String quotaPeriod,
        BigDecimal quotaLimit,
        BigDecimal quotaUsed,
        BigDecimal quotaReserved,
        BigDecimal overageUsd,
        boolean pausedForOverage,
        String quotaWindowStartTime,
        String nextResetTime
) {}
