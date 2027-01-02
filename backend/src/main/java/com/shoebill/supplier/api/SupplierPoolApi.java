package com.shoebill.supplier.api;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import com.shoebill.supplier.dto.AcquiredResourceHandle;
import com.shoebill.supplier.dto.UpstreamAccountCandidate;

/**
 * 上游账号资源池调度与预留契约（模块依赖方向：inference -> supplier）。
 * <p>
 * 覆盖候选账号筛选、成本预估、资源占用获取与释放的完整生命周期：
 * 成功调用 {@link #acquireResource} 会返回带 {@code reservationId} 的句柄并占用并发/余额预留，
 * 请求结束后须按是否产生费用调用 {@link #releaseResource} 释放资源。
 */
public interface SupplierPoolApi {

    /**
     * 获取指定模型下可参与调度的候选账号列表，并排除本次请求已尝试过的账号编码。
     */
    List<UpstreamAccountCandidate> getCandidates(long modelId, Set<String> excludedAccountCodes);

    boolean hasAnySchedulableCandidate(long modelId, Set<String> excludedAccountCodes);

    BigDecimal estimateApiCostUsd(long modelId, long estInputTokens, long estMaxOutputTokens);

    BigDecimal estimateUserCostUsd(long modelId, long estInputTokens, long estMaxOutputTokens);

    AcquiredResourceHandle acquireResource(
            long modelId,
            String accountCode,
            String attemptId,
            long estInputTokens,
            long estMaxOutputTokens
    );

    /**
     * 释放账号并发占用与预留记录；{@code confirmNoCost} 为 {@code true} 时一并退还未消费的余额预留。
     */
    void releaseResource(String reservationId, String accountCode, boolean confirmNoCost);

    boolean verifyReservationOwner(String reservationId, String accountCode);
}
