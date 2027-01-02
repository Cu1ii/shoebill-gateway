package com.shoebill.ratelimiter.api;

import com.google.common.util.concurrent.RateLimiter;
import java.math.BigDecimal;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 单机服务级 QPS 非阻塞限流守卫。
 * <p>基于 Guava {@link RateLimiter} 在令牌桶可用许可内立即放行或立即失败，不进入分布式排队，
 * 也不因模型 429 降速因子而调整；支持在运行期热更新阈值，阈值必须大于等于 1。</p>
 */
public class ServiceQpsGuard {

    private final AtomicReference<BigDecimal> currentQps;
    private final RateLimiter rateLimiter;

    /**
     * 以初始 QPS 创建守卫。
     *
     * @throws NullPointerException 若 {@code initialQps} 为 {@code null}
     * @throws IllegalArgumentException 若 {@code initialQps} 小于 1
     */
    public ServiceQpsGuard(BigDecimal initialQps) {
        BigDecimal validated = validatePositive(initialQps);
        this.currentQps = new AtomicReference<>(validated);
        this.rateLimiter = RateLimiter.create(validated.doubleValue());
    }

    /** 返回当前记录的 QPS 阈值。 */
    public BigDecimal getCurrentQps() {
        return currentQps.get();
    }

    /**
     * 动态更新 QPS 阈值；与当前值数值相等时忽略，小于 1 或为空时拒绝且保持原阈值不变。
     */
    public void updateQps(BigDecimal nextQps) {
        BigDecimal validated = validatePositive(nextQps);
        BigDecimal previous = currentQps.get();
        if (previous.compareTo(validated) == 0) {
            return;
        }
        currentQps.set(validated);
        rateLimiter.setRate(validated.doubleValue());
    }

    /** 非阻塞尝试获取一个 QPS 许可，无可用许可时立即返回 {@code false}。 */
    public boolean tryAcquire() {
        return rateLimiter.tryAcquire();
    }

    private static BigDecimal validatePositive(BigDecimal value) {
        Objects.requireNonNull(value, "service QPS must not be null");
        if (value.compareTo(BigDecimal.ONE) < 0) {
            throw new IllegalArgumentException("service QPS must be >= 1");
        }
        return value;
    }
}
