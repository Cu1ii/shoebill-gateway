package com.shoebill.supplier.dto;

/**
 * 上游账号健康与可调度状态。
 * <p>
 * 仅 {@link #AVAILABLE} 允许直接参与调度（{@link #isSchedulable()} 返回 {@code true}）；
 * 其余状态表示处于冷却、故障、额度/余额不足、凭证失效、人工禁用或探测恢复中等暂不可调度阶段。
 */
public enum AccountHealthStatus {
    AVAILABLE,
    /** 失败后退避冷却中，冷却期满后可恢复。 */
    COOLDOWN,
    UNHEALTHY,
    INSUFFICIENT_BALANCE,
    QUOTA_EXHAUSTED,
    TOKEN_EXPIRED,
    DISABLED,
    /** 探测恢复中，用于验证故障或失效账号是否已恢复可用。 */
    PROBING;

    public boolean isSchedulable() {
        return this == AVAILABLE;
    }
}
