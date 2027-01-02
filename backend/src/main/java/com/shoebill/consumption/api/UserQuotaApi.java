package com.shoebill.consumption.api;

import java.math.BigDecimal;
import com.shoebill.consumption.dto.UserQuotaCheckResult;
import com.shoebill.consumption.dto.UserQuotaReserveResult;

/**
 * 用户额度运行时接口，提供请求前的额度预检、预算预留与预留释放能力。
 * 额度按用户当前账期窗口统计，超限或处于超额暂停状态时拒绝继续预留。
 */
public interface UserQuotaApi {

    /**
     * 预检预估用户成本是否超出可用额度（不占用预算）。
     * 未配置限额时 remainingQuotaUsd 为 null。
     */
    UserQuotaCheckResult precheck(long userId, BigDecimal estimatedUserCostUsd);

    /**
     * 以 reservationId 为标识预留预估用户成本；预留成功返回窗口起点等信息，
     * 供后续结算或释放时关联使用。
     */
    UserQuotaReserveResult reserve(long userId, String reservationId, BigDecimal estimatedUserCostUsd);

    /** 释放指定预留记录占用的额度；reservationId 为空时忽略。 */
    void releaseReservation(long userId, String reservationId);
}
