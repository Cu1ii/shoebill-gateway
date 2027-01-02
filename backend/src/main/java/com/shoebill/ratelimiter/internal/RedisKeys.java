package com.shoebill.ratelimiter.internal;

/**
 * Redis Key 与 LiteTopic 统一命名布局工具，保证 Java 代码与 Lua 脚本访问同一组键。
 * 主要布局：
 * <ul>
 *   <li>{@code shoebill:conc:u/g:*}：用户/分组活跃并发 ZSet，member 为 requestId，score 为租约过期时间戳；</li>
 *   <li>{@code shoebill:waiters:u:*} / {@code shoebill:pub_waiters:g:*}：用户级与分组公共排队 ZSet；</li>
 *   <li>{@code shoebill:ticket:*}：排队票据 Hash（记录维度、入口地址与状态）；</li>
 *   <li>{@code shoebill:reserve:g:*}：饥饿保护锁/容量预留 Hash（holder_req_id、expire_at_ms），为长等待请求预留出队额度；</li>
 *   <li>{@code shoebill:rpm/tpm:*}、{@code shoebill:downscale:*}：分组速率窗口与上游 429 降容因子状态；</li>
 *   <li>{@code shoebill:settle_guard:*}：释放结算幂等防重标记，避免重复扣减并发或重复回退 TPM；</li>
 *   <li>LiteTopic 采用 {@code q_{groupId}_{modelId}_{userId}} 格式，实现分组+模型+用户维度的精细排队通道。</li>
 * </ul>
 */
final class RedisKeys {

    private RedisKeys() {
    }

    static String userConc(long userId, long groupId, long modelId) {
        return "shoebill:conc:u:" + userId + ":g:" + groupId + ":m:" + modelId;
    }

    static String groupConc(long groupId, long modelId) {
        return "shoebill:conc:g:" + groupId + ":m:" + modelId;
    }

    static String waitersUser(long userId) {
        return "shoebill:waiters:u:" + userId;
    }

    static String pubWaiters(long groupId, long modelId) {
        return "shoebill:pub_waiters:g:" + groupId + ":m:" + modelId;
    }

    static String ticket(String requestId) {
        return "shoebill:ticket:" + requestId;
    }

    static String reserve(long groupId, long modelId) {
        return "shoebill:reserve:g:" + groupId + ":m:" + modelId;
    }

    static String rpm(long groupId, long modelId) {
        return "shoebill:rpm:g:" + groupId + ":m:" + modelId;
    }

    static String tpm(long groupId, long modelId) {
        return "shoebill:tpm:g:" + groupId + ":m:" + modelId;
    }

    static String downscale(long modelId) {
        return "shoebill:downscale:m:" + modelId;
    }

    static String settleGuard(String requestId) {
        return "shoebill:settle_guard:" + requestId;
    }

    static String liteTopic(long groupId, long modelId, long userId) {
        return "q_" + groupId + "_" + modelId + "_" + userId;
    }
}
