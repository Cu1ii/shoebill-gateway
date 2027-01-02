package com.shoebill.ratelimiter.dto;

import java.util.Objects;

/**
 * 并发租约句柄与 TPM 结算快照。
 * <p>{@code requestId} 作为并发有序集合中的成员标识与结算幂等键；{@code estTokens} 是准入/放行时预扣的 Token 数，
 * {@code groupTpm} 是该次预扣对应的组 TPM 桶容量快照，释放时按 {@code estTokens - actualTokens} 回补并以上限封顶。
 * 句柄本身不续期也不证明租约尚未过期，正式租约需通过门面注册心跳并在结束时调用释放结算。</p>
 */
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
