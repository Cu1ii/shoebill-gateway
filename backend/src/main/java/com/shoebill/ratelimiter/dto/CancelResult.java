package com.shoebill.ratelimiter.dto;

import java.util.Objects;

/**
 * 排队票据取消/超时操作的原子结果，两个字段均非 {@code null}。
 * <p>仅原状态为 {@code WAITING} 时返回 {@code code="CANCELLED_IN_QUEUE"}，并将 {@code state} 置为
 * 请求的 {@code CANCELLED} 或 {@code TIMED_OUT}；票据已放行、已终态或不存在时返回 {@code code="ALREADY_GRANTED"}，
 * {@code state} 为票据当前状态或 {@code "MISSING"}，且不触碰已产生的并发租约。</p>
 */
public record CancelResult(
        String code,
        String state
) {
    public CancelResult {
        Objects.requireNonNull(code, "code must not be null");
        Objects.requireNonNull(state, "state must not be null");
    }
}
