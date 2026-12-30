package com.shoebill.ratelimiter;

import java.math.BigDecimal;
import java.util.Objects;

public record PolicyParams(
        long userConcLimit,
        long totalModelConc,
        BigDecimal groupPercent,
        long groupRpm,
        long groupTpm,
        long starvationThresholdMs
) {
    public PolicyParams {
        Objects.requireNonNull(groupPercent, "groupPercent must not be null");
    }
}
