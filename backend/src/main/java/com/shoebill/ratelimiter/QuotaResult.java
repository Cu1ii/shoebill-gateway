package com.shoebill.ratelimiter;

public record QuotaResult(
        boolean ok,
        long quotaLimitMicro,
        long usedAfterMicro,
        long remainingMicro,
        long windowStartMs,
        long resetMs
) {
}
