package com.shoebill.consumption;

import java.math.BigDecimal;

public record UserQuotaCheckResult(
        boolean allowed,
        BigDecimal remainingQuotaUsd,
        String resetTime,
        boolean pausedForOverage
) {}
