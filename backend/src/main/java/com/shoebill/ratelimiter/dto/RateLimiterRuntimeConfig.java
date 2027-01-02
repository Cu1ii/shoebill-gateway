package com.shoebill.ratelimiter.dto;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * 限流模块运行期静态配置。
 * <p><b>租约与交接：</b>{@code leaseTtlMs} 为正式租约 TTL，{@code heartbeatIntervalMs} 为后台续期间隔（应小于 TTL），
 * {@code handoffLeaseMs} 为排队放行后等待回调接管的短租约时长，{@code internalToken} 用于内网接管回调鉴权。</p>
 * <p><b>上游 429 降速与恢复：</b>有效模型并发按当前因子缩放；非冷却期上报以 {@code upstream429Factor} 叠乘锚点因子、
 * 以 {@code upstream429MinFactor} 保底，冷却窗口由 {@code upstream429CooldownMs} 控制；距上次 429 超过
 * {@code upstream429RecoverAfterMs} 后，按每分钟 {@code upstream429RecoverStep} 线性恢复，最高恢复至 {@code 1}。</p>
 * <p><b>RocketMQ 与 Lite 订阅：</b>{@code liteActiveChannel} 用于跨实例广播活跃 Lite Topic；
 * 接入与鉴权由 endpoints/AK/SK/SSL 配置决定，排队消息使用 {@code waitTopic}/{@code waitTag}，消费组为
 * {@code waitConsumerGroup}；{@code liteSelective} 开启时仅订阅活跃 Lite Topic，空闲超过 {@code idleUnsubscribeSeconds} 后取消订阅。
 * 紧凑构造器仅强制校验 {@code instanceId}、{@code internalToken} 与 {@code rocketmqEndpoints} 非空，其余范围约束由外部配置校验保证。</p>
 */
public record RateLimiterRuntimeConfig(
        String instanceId,
        String internalToken,
        long leaseTtlMs,
        long handoffLeaseMs,
        long heartbeatIntervalMs,
        long upstream429CooldownMs,
        BigDecimal upstream429Factor,
        BigDecimal upstream429MinFactor,
        long upstream429RecoverAfterMs,
        BigDecimal upstream429RecoverStep,
        String liteActiveChannel,
        String rocketmqEndpoints,
        String rocketmqAccessKey,
        String rocketmqSecretKey,
        boolean rocketmqEnableSsl,
        String waitTopic,
        String waitTag,
        String waitConsumerGroup,
        boolean liteSelective,
        long idleUnsubscribeSeconds
) {
    public RateLimiterRuntimeConfig {
        Objects.requireNonNull(instanceId, "instanceId must not be null");
        Objects.requireNonNull(internalToken, "internalToken must not be null");
        Objects.requireNonNull(rocketmqEndpoints, "rocketmqEndpoints must not be null");
    }
}
