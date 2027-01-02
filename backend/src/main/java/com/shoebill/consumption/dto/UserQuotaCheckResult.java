package com.shoebill.consumption.dto;

import java.math.BigDecimal;

/**
 * 用户额度预检结果。
 *
 * @param allowed            是否允许通过预检
 * @param remainingQuotaUsd  剩余可用额度（美元），不限额时为 null
 * @param resetTime          当前额度窗口重置时间，无窗口信息时为 null
 * @param pausedForOverage   是否因超额处于暂停状态
 */
public record UserQuotaCheckResult(
        boolean allowed,
        BigDecimal remainingQuotaUsd,
        String resetTime,
        boolean pausedForOverage
) {}
