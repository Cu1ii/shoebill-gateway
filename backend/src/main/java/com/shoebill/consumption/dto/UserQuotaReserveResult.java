package com.shoebill.consumption.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 用户额度预留结果，记录预留是否成功及其对应的额度窗口上下文。
 *
 * @param reserved           是否预留成功
 * @param reservationId      预留标识
 * @param remainingQuotaUsd  剩余可用额度（美元），不限额时为 null
 * @param resetTime          当前额度窗口重置时间
 * @param windowStartTime    当前额度窗口起点，用于后续跨窗口结算保护
 * @param pausedForOverage   是否因超额处于暂停状态
 */
public record UserQuotaReserveResult(
        boolean reserved,
        String reservationId,
        BigDecimal remainingQuotaUsd,
        String resetTime,
        LocalDateTime windowStartTime,
        boolean pausedForOverage
) {}
