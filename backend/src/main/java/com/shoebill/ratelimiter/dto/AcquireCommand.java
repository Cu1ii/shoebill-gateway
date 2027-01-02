package com.shoebill.ratelimiter.dto;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 单次请求的限流准入与入队参数快照。
 * <p>{@code estTokens} 用于 TPM 预扣；{@code totalModelConc} 为模型总并发基准，组并发上限按降速后的模型并发乘
 * {@code groupPercent}（百分比）并向上取整得到；{@code groupRpm}/{@code groupTpm} 非正数时表示关闭对应速率限制。
 * GCRA RPM 按请求间隔推进理论到达时间（TAT），不预支未来额度，空闲后随时间自然恢复准入资格。
 * {@code userQueueLimit} 为该用户在全局范围的最大排队数，{@code maxWaitSeconds} 为排队截止时长，
 * {@code ingressUrl} 供跨实例放行时回调本机接管（为空时归一化为空串）。入队后放行会重新查询最新 {@link PolicyParams}，
 * 但排队消息仍携带本快照用于超时与回滚结算。</p>
 */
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
