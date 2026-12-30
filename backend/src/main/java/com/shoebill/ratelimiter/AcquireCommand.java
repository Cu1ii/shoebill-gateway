package com.shoebill.ratelimiter;

import java.math.BigDecimal;
import java.util.Objects;

public record AcquireCommand(
        String requestId,
        long userId,
        long groupId,
        long modelId,
        long estTokens,
        long userConcLimit,
        long totalModelConc,
        BigDecimal groupPercent,
        long groupRpm,
        long groupTpm,
        long userQueueLimit,
        long maxWaitSeconds,
        String ingressUrl
) {
    public AcquireCommand {
        Objects.requireNonNull(requestId, "requestId must not be null");
        Objects.requireNonNull(groupPercent, "groupPercent must not be null");
        ingressUrl = ingressUrl == null ? "" : ingressUrl;
    }
}
