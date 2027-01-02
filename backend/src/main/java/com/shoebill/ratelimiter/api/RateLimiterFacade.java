package com.shoebill.ratelimiter.api;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import org.apache.rocketmq.client.apis.ClientException;
import com.shoebill.ratelimiter.dto.AcquireCommand;
import com.shoebill.ratelimiter.dto.AcquireDecision;
import com.shoebill.ratelimiter.dto.CancelResult;
import com.shoebill.ratelimiter.dto.LeaseHandle;

/**
 * 分布式限流、排队调度与租约生命周期门面。
 * <p>准入按单用户并发、组并发、GCRA RPM 间隔与连续 TPM 余额顺序原子判定，并优先遵守已有排队与饥饿预留约束。
 * 排队票据经历 {@code WAITING}、{@code GRANTED} 交接短租约、正式租约（心跳续期）以及释放结算等阶段；
 * 上游 429 会按模型维度动态收缩有效并发，安静期后线性恢复。接口中的默认方法提供空实现或中性读数，
 * 供非完整实现覆写或保持兼容。</p>
 */
public interface RateLimiterFacade {
    /**
     * 原子尝试直接准入，不满足准入条件时尝试登记排队票据；本方法不发布 RocketMQ 排队消息。
     * 决策包括 {@code DIRECT_GRANTED}、{@code ENQUEUED}、{@code REJECT_SINGLE_OVER_TPM} 与 {@code REJECT_QUEUE_FULL}。
     */
    AcquireDecision acquireOrEnqueue(AcquireCommand command);

    /**
     * 执行准入并在结果为 {@code ENQUEUED} 时发布 Lite 排队消息、维护订阅及触发入队指标回调。
     * 若消息发送失败，会尽力撤销刚写入的排队票据并向上抛出 {@link ClientException}。
     */
    AcquireDecision acquireOrEnqueueWithPublish(AcquireCommand command, String modelCode, String groupName)
            throws ClientException;

    /**
     * 将仍处于 {@code WAITING} 的票据原子迁移到目标终态并清理排队索引，不影响已占用的并发租约。
     * 目标状态仅接受 {@code CANCELLED} 或 {@code TIMED_OUT}（其余按 {@code CANCELLED} 处理）；
     * 已放行或票据不存在时返回 {@code ALREADY_GRANTED}。
     */
    CancelResult cancelTicket(String requestId, String targetState);

    /**
     * 注销租约心跳、释放用户/组并发额度并按实际 Token 用量结算 TPM 预扣差额。
     * 通过请求级结算哨兵保证幂等，仅首次有效调用执行扣减回补并将票据标记为 {@code RELEASED}。
     */
    void releaseAndSettle(LeaseHandle lease, long actualTokens);

    /**
     * 将排队放行产生的交接短租约转为正式租约：对仍存在的并发记录按正式 TTL 续期，并纳入后台心跳续期集合。
     */
    void promoteToFormalLease(LeaseHandle lease);

    /**
     * 批量续期仍存在的并发租约（不重新创建已过期租约）。
     *
     * @return 实际完成续期且到期时间发生更新的租约项数量
     */
    int renewLeases(List<LeaseHandle> activeLeases);

    /**
     * 上报一次模型上游 429：冷却窗口外按配置的乘数下调锚点因子且不低于下限，
     * 冷却窗口内的重复上报不继续叠乘；返回本次事件后的当前降速因子。
     */
    BigDecimal reportUpstream429(long modelId);

    /** 关闭排队消费者、Lite 订阅管理、租约心跳与消息通信资源；超时语义由具体实现决定。 */
    void shutdown(Duration timeout);

    /** 将租约加入后台周期心跳续期集合（不立即改变 Redis 到期时间）。 */
    default void registerFormalLease(LeaseHandle lease) {
    }

    /** 从后台周期心跳续期集合移除指定请求租约，不主动释放远端并发额度。 */
    default void unregisterFormalLease(String requestId) {
    }

    /** 读取计入静默恢复后的当前模型降速因子；未实现时返回 {@code 1.000000}。 */
    default BigDecimal readCurrentDownscaleFactor(long modelId) {
        return new BigDecimal("1.000000");
    }

    /** 读取清理过期项后的组当前活跃并发租约数。 */
    default long readGroupActiveConcurrency(long groupId, long modelId) {
        return 0L;
    }

    /** 读取清理过期项后的用户在指定组与模型下的活跃并发租约数。 */
    default long readUserActiveConcurrency(long userId, long groupId, long modelId) {
        return 0L;
    }

    /** 读取用户跨模型尚未过宽限期的排队票据数。 */
    default long readUserQueuedCount(long userId) {
        return 0L;
    }

    /** 读取组当前未过期的饥饿预留持有者请求 ID；无有效预留时返回 {@code null}。 */
    default String readStarvationHolder(long groupId, long modelId) {
        return null;
    }

    /** 探测限流依赖的 Redis 连通性，异常时返回 {@code false}。 */
    default boolean pingRedis() {
        return true;
    }

    /** 根据本机当前仍有排队请求的 Lite Topic 集合对账订阅关系（用于选择性订阅模式）。 */
    default void reconcileActiveLiteTopics(List<String> localQueuedLiteTopics) {
    }

    /** 关闭排队消息消费者及其关联订阅管理，不影响租约心跳。 */
    default void closeWaitConsumer() {
    }

    /** 停止后台租约心跳调度。 */
    default void stopHeartbeat() {
    }
}
