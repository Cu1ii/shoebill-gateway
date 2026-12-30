package com.shoebill.ratelimiter;

import java.util.Objects;

public record LeaseHandle(
        String requestId,
        long userId,
        long groupId,
        long modelId,
        long estTokens,
        long groupTpm
) {
    public LeaseHandle {
        Objects.requireNonNull(requestId, "requestId must not be null");
    }
}
