package com.shoebill.ratelimiter;

import java.util.Objects;

public record QuotaCommand(
        String mode,
        long userId,
        long quotaLimitMicro,
        long periodMs,
        long initWindowStartMs,
        long initUsedMicro,
        long deltaMicro
) {
    public QuotaCommand {
        Objects.requireNonNull(mode, "mode must not be null");
    }
}
