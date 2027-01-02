package com.shoebill.ratelimiter.dto;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 排队放行时实时生效的策略参数。
 * <p>{@code totalModelConc} 会乘以当前模型的上游 429 降速因子后再按比例折算组并发；
 * {@code groupPercent} 为百分比且不可为 {@code null}，{@code groupRpm}/{@code groupTpm} 非正数表示不启用对应限制。
 * 当票据等待时长达到 {@code starvationThresholdMs} 且组容量暂不足时，可为等待超阈值的票据建立短期饥饿预留，
 * 防止新到直连请求持续插队；个人并发检查始终先于预留锁占用。</p>
 */
public record PolicyParams(
        long userConcLimit,
        long totalModelConc,
        BigDecimal groupPercent,
        long groupRpm,
        long groupTpm,
        long starvationThresholdMs
) {
    public PolicyParams {
        Objects.requireNonNull(groupPercent, "groupPercent must not be null");
    }
}
