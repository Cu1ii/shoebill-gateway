package com.shoebill.consumption.dto;

import java.math.BigDecimal;

/**
 * 用户额度汇总视图，展示指定账期窗口内的额度上限、已用与预留金额、超额情况，
 * 以及窗口起点和下次重置时间；金额单位均为美元。
 *
 * @param userId               用户 ID
 * @param userCode             用户编码
 * @param quotaPeriod          额度周期（5h、1w 或 1m），未配置时为 null
 * @param quotaLimit           额度上限，null 表示不限额
 * @param quotaUsed            当前窗口已结算使用额度
 * @param quotaReserved        当前窗口已预留未结算额度
 * @param overageUsd           当前窗口累计超额费用
 * @param pausedForOverage     是否因超额暂停额度使用
 * @param quotaWindowStartTime 当前额度窗口起点时间
 * @param nextResetTime        下次窗口重置时间
 */
public record UserQuotaSummary(
        long userId,
        String userCode,
        String quotaPeriod,
        BigDecimal quotaLimit,
        BigDecimal quotaUsed,
        BigDecimal quotaReserved,
        BigDecimal overageUsd,
        boolean pausedForOverage,
        String quotaWindowStartTime,
        String nextResetTime
) {}
