package com.shoebill.supplier;

public enum AccountHealthStatus {
    AVAILABLE,
    COOLDOWN,
    UNHEALTHY,
    INSUFFICIENT_BALANCE,
    QUOTA_EXHAUSTED,
    TOKEN_EXPIRED,
    DISABLED,
    PROBING;

    public boolean isSchedulable() {
        return this == AVAILABLE;
    }
}
