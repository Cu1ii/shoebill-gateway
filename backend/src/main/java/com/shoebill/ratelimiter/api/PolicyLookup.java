package com.shoebill.ratelimiter.api;

import com.shoebill.ratelimiter.dto.PolicyParams;

/**
 * 按用户、资源组与模型维度查询当前生效限流策略的回调契约。
 * <p>排队票据被唤醒放行时会重新调用该查询，而非完全沿用入队时的策略快照；
 * 返回 {@code null} 表示策略不存在或模型/分组策略已失效，消费端将按过期策略取消该排队票据。</p>
 */
@FunctionalInterface
public interface PolicyLookup {
    /**
     * 查询指定三元组的最新策略参数。
     *
     * @return 当前生效的策略；无可用策略时返回 {@code null}
     */
    PolicyParams lookup(long userId, long groupId, long modelId);
}
