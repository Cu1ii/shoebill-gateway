package com.shoebill.ratelimiter;

import java.util.Objects;

public record CancelResult(
        String code,
        String state
) {
    public CancelResult {
        Objects.requireNonNull(code, "code must not be null");
        Objects.requireNonNull(state, "state must not be null");
    }
}
