package com.shoebill.ratelimiter.dto;

import java.util.Objects;

/**
 * 限流准入结果。
 * <p>{@code decision} 由门面返回，常见值包括 {@code DIRECT_GRANTED}、{@code ENQUEUED}、
 * {@code REJECT_SINGLE_OVER_TPM}（预估 Token 超过组 TPM）与 {@code REJECT_QUEUE_FULL}（用户排队已满）；
 * 拒绝类结果由实现附带错误码（分别为 {@code "200002"}、{@code "200003"}）。
 * {@code triggerCondition} 记录触发排队或拒绝的原因，空值归一化为 {@code "none"}。
 * {@code lease} 始终携带本次请求的标识与结算快照，非放行决策下不代表已持有有效并发租约。</p>
 */
public record AcquireDecision(
        String decision,
        String triggerCondition,
        String errorCode,
        LeaseHandle lease
) {
    public AcquireDecision {
        Objects.requireNonNull(decision, "decision must not be null");
        triggerCondition = triggerCondition == null ? "none" : triggerCondition;
    }
}
