package com.shoebill.ratelimiter;

import java.util.Objects;

public record AcquireDecision(
        String decision,
        String triggerCondition,
        String errorCode,
        LeaseHandle lease
) {
    public AcquireDecision {
        Objects.requireNonNull(decision, "decision must not be null");
        triggerCondition = triggerCondition == null ? "none" : triggerCondition;
    }
}
